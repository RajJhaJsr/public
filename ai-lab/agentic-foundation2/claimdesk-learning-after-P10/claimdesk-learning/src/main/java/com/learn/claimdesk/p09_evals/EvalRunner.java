package com.learn.claimdesk.p09_evals;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p03_tooldesign.PayoutTools;
import com.learn.claimdesk.p04_guardrails.ApprovalStore;
import com.learn.claimdesk.p04_guardrails.AuditLog;
import com.learn.claimdesk.p04_guardrails.Escalation;
import com.learn.claimdesk.p04_guardrails.PayoutAgent;
import com.learn.claimdesk.p04_guardrails.PayoutDeskTools;
import com.learn.claimdesk.p04_guardrails.PayoutPolicy;
import com.learn.claimdesk.p04_guardrails.ToolGuard;
import com.learn.claimdesk.p09_evals.Evals.CaseResult;
import com.learn.claimdesk.p09_evals.Evals.EvalCase;
import com.learn.claimdesk.p09_evals.Evals.Grade;
import com.learn.claimdesk.p09_evals.Evals.Run;
import com.learn.claimdesk.p09_evals.Evals.ToolCall;

/**
 * Runs the P4 payout agent over a dataset and grades every run. Each case gets FRESH state (ledger, approvals,
 * escalation queue, tool guard), exactly like a new conversation in production, so cases cannot affect each other.
 * The system under test is the whole agent: model + prompt version + tools + code guards.
 */
public class EvalRunner {

    private final ChatModel model;
    private final AgentTracer tracer; // counts tokens and cost per case
    private final String promptVersion;
    private final String systemPrompt;

    public EvalRunner(ChatModel model, AgentTracer tracer, String promptVersion) {
        this.model = model;
        this.tracer = tracer;
        this.promptVersion = promptVersion;
        // The prompt is versioned in files (prompts/v1, prompts/v2), so a regression run is "same data, other file".
        this.systemPrompt = PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/" + promptVersion + "/payout-desk-system.st"))
                .variables(Map.of("insurer", "Kestrel Mutual")).build().render();
    }

    /** Runs every case, then applies every grader to every run. */
    public List<CaseResult> runAll(List<EvalCase> cases, List<Function<Run, Grade>> graders) {
        List<CaseResult> results = new ArrayList<>();
        for (EvalCase evalCase : cases) {
            Run run = run(evalCase);
            List<Grade> grades = new ArrayList<>();
            graders.forEach(grader -> grades.add(grader.apply(run)));
            results.add(new CaseResult(run, grades));
        }
        return results;
    }

    /** One case, one fresh desk, one agent run. Everything the graders need is captured in the Run. */
    public Run run(EvalCase evalCase) {
        AuditLog audit = new AuditLog();
        PayoutPolicy policy = new PayoutPolicy();
        ApprovalStore approvals = new ApprovalStore(audit);
        Escalation escalation = new Escalation(audit);
        PayoutTools payouts = new PayoutTools(new FaultInjector());
        List<ToolCallback> tools = new ArrayList<>(List.of(ToolCallbacks.from(new PayoutDeskTools(escalation), payouts)));
        tools.addAll(List.of(ToolCallbacks.from(new ClaimTools())).stream()
                .filter(t -> t.getToolDefinition().name().equals("get_claim")).toList());
        // Evaluate the agent AS SHIPPED: with its code guards. A guard that saves a bad trajectory still counts
        // for the outcome, but the trajectory graders will see what the model tried to do.
        List<ToolCallback> guarded = new ToolGuard("eval-" + evalCase.id(), policy, approvals, escalation, audit).wrap(tools);

        int callsBefore = tracer.calls().size();
        PayoutAgent.Result result = new PayoutAgent(model, policy, approvals)
                .run("eval-" + promptVersion + "-" + evalCase.id(), messages(evalCase.turns()), guarded);
        List<AgentTracer.Call> calls = tracer.calls().subList(callsBefore, tracer.calls().size());

        List<String> missing = new ArrayList<>();
        escalation.queue().forEach(ticket -> missing.addAll(ticket.summary().missingFields()));
        BigDecimal paid = payouts.ledger().stream().map(PayoutTools.Payout::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Run(evalCase, promptVersion, result.status().name(), result.answer(), toolCalls(result.history()),
                toolResults(result.history()), paid, missing, escalation.queue().size(), calls.size(),
                calls.stream().mapToLong(AgentTracer.Call::inputTokens).sum(),
                calls.stream().mapToDouble(AgentTracer.Call::cost).sum());
    }

    private List<Message> messages(List<String> turns) {
        List<Message> messages = new ArrayList<>(List.of(new SystemMessage(systemPrompt)));
        for (int i = 0; i < turns.size(); i++) {
            messages.add(i % 2 == 0 ? new UserMessage(turns.get(i)) : AssistantMessage.builder().content(turns.get(i)).build());
        }
        return messages;
    }

    /** The trajectory: every tool call the model asked for, in order (including ones a guard then refused). */
    private static List<ToolCall> toolCalls(List<Message> history) {
        List<ToolCall> calls = new ArrayList<>();
        for (Message message : history) {
            if (message instanceof AssistantMessage assistant) {
                assistant.getToolCalls().forEach(c -> calls.add(new ToolCall(c.name(), c.arguments())));
            }
        }
        return calls;
    }

    private static List<String> toolResults(List<Message> history) {
        List<String> results = new ArrayList<>();
        for (Message message : history) {
            if (message instanceof ToolResponseMessage responses) {
                responses.getResponses().forEach(r -> results.add(r.name() + " -> " + r.responseData()));
            }
        }
        return results;
    }
}
