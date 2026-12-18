package com.learn.claimdesk.p11_reliability;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.UnaryOperator;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;

import com.learn.claimdesk.core.FaultInjector.FaultException;
import com.learn.claimdesk.p03_tooldesign.ToolResult;
import com.learn.claimdesk.p10_multiagent.AgentDefinition;
import com.learn.claimdesk.p11_reliability.Results.SubagentError;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * Runs one subagent (P10 style: its own ChatClient, system prompt and tools) so that it NEVER throws and never lies:
 * <ol>
 * <li>Transient failures (timeout, 429, 529) are retried right here, inside the subagent, with backoff. The
 * coordinator never hears about a blip that a retry fixed.</li>
 * <li>When retries run out, the tool returns a structured error to the model, which reports partial results plus
 * a {@link SubagentError} (its prompt asks for that; P11Script plays it).</li>
 * <li>If the agent itself breaks, the result is still a structured FAILED result.</li>
 * </ol>
 * {@link NaiveScans} shows the two ways to get this wrong.
 */
public class ResilientSubagent {

    public static final int MAX_ATTEMPTS = 3;

    public static final AgentDefinition SCANNER = new AgentDefinition("invoice-scanner",
            "Scans one batch of archived claims for suspicious repair invoices.", """
            ROLE: invoice-scanner
            Scan your batch page by page until nextPage is null. Reply with JSON (agent, scope, itemsChecked,
            itemsInScope, findings, error). Every finding cites its invoice id, system and date.
            If a source still fails after the automatic retries, do not hide it and do not stop silently: report what
            you checked, your partial findings, and an error with what you tried, what is not covered and alternatives.
            "Nothing found" in a fully scanned batch is a valid result.""", List.of("scan_invoices"));

    public static final AgentDefinition SHOP_CHECKER = new AgentDefinition("shop-register",
            "Checks a repair shop's standing in the supplier register and the companies registry.", """
            ROLE: shop-register
            Read the shop's entry in both registers. Report every value with its record id, system and as-of date.
            If the registers disagree, report both values; do not pick one. The coordinator decides.""",
            List.of("get_shop_record"));

    private final ChatModel model;
    private final InvoiceArchive archive;
    private final Duration backoff;
    private final List<String> retryLog = Collections.synchronizedList(new ArrayList<>());

    public ResilientSubagent(ChatModel model, InvoiceArchive archive, Duration backoff) {
        this.model = model;
        this.archive = archive;
        this.backoff = backoff;
    }

    public SubagentResult scanBatch(String batchId) {
        return run(SCANNER, scope(batchId), InvoiceArchive.BATCH_SIZE, scanTask(batchId));
    }

    /** Phase 2. The task carries the phase-1 summary: the subagent cannot see phase 1 any other way (P10). */
    public SubagentResult checkShop(String shop, String phaseSummary) {
        String task = "Goal: establish the standing of " + shop + " in both registers.\n" + phaseSummary
                + "\nQuality bar: every value with record id, system and as-of date; disagreements reported, not resolved.";
        return run(SHOP_CHECKER, shop, 2, task);
    }

    private SubagentResult run(AgentDefinition agent, String scope, int itemsInScope, String task) {
        try {
            String reply = client(agent, RetryingTool::new).prompt().user(task).call().content();
            return Results.JSON.readValue(reply, SubagentResult.class);
        }
        catch (RuntimeException e) {
            // The agent broke (unreadable output, a bug, the model API down). Still an answer, never a throw:
            // one broken subagent must not take the other four down with it.
            return SubagentResult.failed(agent.name(), scope, itemsInScope, new SubagentError("AGENT_FAILED",
                    agent.name(), List.of("1 run: " + e.getMessage()), scope, List.of("re-run this item")));
        }
    }

    public List<String> retryLog() {
        synchronized (retryLog) {
            return List.copyOf(retryLog);
        }
    }

    /** A ChatClient for one agent: its prompt, and ONLY its own tools, each wrapped (retrying, or not). */
    ChatClient client(AgentDefinition agent, UnaryOperator<ToolCallback> wrap) {
        List<ToolCallback> tools = new ArrayList<>();
        for (ToolCallback tool : ToolCallbacks.from(archive)) {
            if (agent.allowedTools().contains(tool.getToolDefinition().name())) {
                tools.add(wrap.apply(tool));
            }
        }
        return ChatClient.builder(model).defaultSystem(agent.systemPrompt()).defaultToolCallbacks(tools).build();
    }

    static String scope(String batchId) {
        return batchId + " " + InvoiceArchive.claimRange(batchId);
    }

    static String scanTask(String batchId) {
        return "Scan batch " + batchId + " (claims " + InvoiceArchive.claimRange(batchId) + ") for suspicious repair "
                + "invoices. Quality bar: every page read; every finding cited; anything not read reported as a gap.";
    }

    /** Wraps a tool: retries transient faults with exponential backoff, then returns a structured error. */
    private class RetryingTool implements ToolCallback {
        private final ToolCallback inner;

        RetryingTool(ToolCallback inner) {
            this.inner = inner;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return inner.getToolDefinition();
        }

        @Override
        public String call(String input) {
            String name = getToolDefinition().name();
            List<String> attempts = new ArrayList<>();
            for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                try {
                    return inner.call(input);
                }
                catch (ToolExecutionException e) {
                    // @Tool methods wrap what they throw in ToolExecutionException; the cause says what happened.
                    if (!(e.getCause() instanceof FaultException fault)) {
                        throw e; // not transient (bad input, a bug): the same input would fail the same way
                    }
                    attempts.add("attempt " + attempt + ": " + fault.fault());
                    if (attempt < MAX_ATTEMPTS) {
                        long waitMs = backoff.toMillis() << (attempt - 1); // 10, 20 ms... (P13 adds jitter)
                        retryLog.add(name + " " + input + " " + fault.fault() + " -> retry in " + waitMs + " ms");
                        System.out.println("  [retry] " + name + " " + input + " " + fault.fault() + " -> retry in "
                                + waitMs + " ms");
                        sleep(waitMs);
                    }
                }
            }
            // Retries are used up: tell the MODEL, in a structure it can act on (P3's ToolResult), not "failed".
            return Results.JSON.writeValueAsString(new ToolResult(true, ToolResult.Category.TRANSIENT, true,
                    name + " " + input + " still failing after " + MAX_ATTEMPTS + " attempts", null, attempts,
                    "Re-read the missing pages after the invoices-db maintenance window (02:00-04:00), "
                            + "or read them from the nightly export (data as of yesterday)."));
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while backing off", e);
        }
    }
}
