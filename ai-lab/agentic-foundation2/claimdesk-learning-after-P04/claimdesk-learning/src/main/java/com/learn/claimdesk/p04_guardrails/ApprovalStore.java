package com.learn.claimdesk.p04_guardrails;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.tool.ToolCallback;

import com.learn.claimdesk.p03_tooldesign.ToolResult;

/**
 * Runs that wait for an adjuster: the saved state a paused agent resumes from.
 * <p>
 * A paused run is just data: the prompt that was sent, the reply that asked for the payout, and
 * the tools. Nothing waits in memory on a thread; the adjuster may decide hours later, and any
 * agent instance can resume the run from here. In production this is a database table, and the
 * saved reply must be tamper-proof: whoever can edit it can make any tool run with any arguments.
 */
public class ApprovalStore {

    public enum State {
        PENDING_APPROVAL, APPROVED, REJECTED, RESUMED
    }

    /** One paused run. This version handles one payout per pause, which is all the agent asks for. */
    public record PendingRun(String runId, Prompt prompt, ChatResponse reply, List<ToolCallback> tools,
            List<String> awaitingKeys, String claimId, BigDecimal amount, State state, String decidedBy,
            String reason) {

        PendingRun with(State newState, String who, String why) {
            return new PendingRun(runId, prompt, reply, tools, awaitingKeys, claimId, amount, newState, who, why);
        }
    }

    private final AuditLog audit;
    private final Map<String, PendingRun> runs = new LinkedHashMap<>();
    private final Set<String> approvedPayouts = new HashSet<>(); // "CLM-1008:3400" - read by the ToolGuard

    public ApprovalStore(AuditLog audit) {
        this.audit = audit;
    }

    /** Saves a run that Spring AI paused because a tool call needs a person's confirmation. */
    public PendingRun park(String runId, Prompt prompt, ChatResponse reply, List<ToolCallback> tools,
            List<String> awaitingKeys) {
        AssistantMessage.ToolCall call = callWithKey(reply, awaitingKeys.get(0));
        String claimId = ToolGuard.stringArg(call.arguments(), "claimId");
        BigDecimal amount = ToolGuard.amountArg(call.arguments());
        PendingRun run = new PendingRun(runId, prompt, reply, tools, List.copyOf(awaitingKeys), claimId, amount,
                State.PENDING_APPROVAL, null, null);
        runs.put(runId, run);
        audit.record("agent(" + runId + ")", call.name() + call.arguments(), AuditLog.Outcome.PENDING_APPROVAL,
                "payout of " + amount + " on " + claimId + " needs an adjuster's approval; run saved");
        return run;
    }

    public void approve(String runId, String adjuster, String reason) {
        PendingRun run = decide(runId, State.APPROVED, adjuster, reason);
        approvedPayouts.add(key(run.claimId(), run.amount()));
        audit.record(adjuster, "approve payout " + run.amount() + " on " + run.claimId(), AuditLog.Outcome.APPROVED, reason);
    }

    public void reject(String runId, String adjuster, String reason) {
        PendingRun run = decide(runId, State.REJECTED, adjuster, reason);
        audit.record(adjuster, "reject payout " + run.amount() + " on " + run.claimId(), AuditLog.Outcome.REJECTED, reason);
    }

    public PendingRun get(String runId) {
        PendingRun run = runs.get(runId);
        if (run == null) {
            throw new IllegalArgumentException("No paused run '" + runId + "'");
        }
        return run;
    }

    public List<PendingRun> waiting() {
        return runs.values().stream().filter(r -> r.state() == State.PENDING_APPROVAL).toList();
    }

    /**
     * The adjuster's decision in Spring AI's terms: one ToolCallDecision per tool call of the saved
     * reply (Spring AI requires a decision for EVERY call of the batch). Calls that never needed
     * approval are allowed; a rejected payout answers the model with a structured BUSINESS error.
     */
    public ToolCallDecisions decisionsFor(String runId) {
        PendingRun run = get(runId);
        if (run.state() == State.PENDING_APPROVAL || run.state() == State.RESUMED) {
            // Resuming twice would run the payout call twice: a decision is used exactly once.
            throw new IllegalStateException("Run " + runId + " cannot resume: it is " + run.state());
        }
        List<ToolCallDecision> decisions = new ArrayList<>();
        for (String key : ToolCallDecisions.toolCallKeys(run.reply().getResult().getOutput())) {
            if (run.awaitingKeys().contains(key) && run.state() == State.REJECTED) {
                String result = ToolGuard.json(ToolResult.business("REJECTED_BY_ADJUSTER: " + run.reason(),
                        "An adjuster reviewed this payment and did not approve it: " + run.reason()));
                decisions.add(ToolCallDecision.deny(key, result));
            }
            else {
                decisions.add(ToolCallDecision.allow(key));
            }
        }
        runs.put(runId, run.with(State.RESUMED, run.decidedBy(), run.reason()));
        return new ToolCallDecisions(decisions);
    }

    /**
     * Defence in depth for the ToolGuard: was THIS payout (claim + amount) approved by a person?
     * Using the approval removes it. One approval pays once: if it stayed on record, any later call
     * for the same claim and amount, from any conversation, would ride on it (stage 3d caught that).
     */
    public boolean consumeApproval(String claimId, BigDecimal amount) {
        return approvedPayouts.remove(key(claimId, amount));
    }

    private PendingRun decide(String runId, State state, String adjuster, String reason) {
        PendingRun run = get(runId);
        if (run.state() != State.PENDING_APPROVAL) {
            throw new IllegalStateException("Run " + runId + " was already decided: " + run.state());
        }
        PendingRun decided = run.with(state, adjuster, reason);
        runs.put(runId, decided);
        return decided;
    }

    private static AssistantMessage.ToolCall callWithKey(ChatResponse reply, String key) {
        AssistantMessage message = reply.getResult().getOutput();
        int index = ToolCallDecisions.toolCallKeys(message).indexOf(key);
        return message.getToolCalls().get(index);
    }

    private static String key(String claimId, BigDecimal amount) {
        return claimId + ":" + amount.stripTrailingZeros().toPlainString();
    }
}
