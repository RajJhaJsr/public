package com.example.bankguard;

import com.example.bankguard.core.*;

import java.time.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;

import static com.example.bankguard.StubChatModel.*;

public final class GuardrailLab {
    static final RefundPolicy.Actor SUPPORT = new RefundPolicy.Actor("agent-1", RefundPolicy.Role.SUPPORT_AGENT);
    static final RefundPolicy.Actor REVIEWER = new RefundPolicy.Actor("reviewer-1", RefundPolicy.Role.APPROVER);
    static final RefundPolicy.Actor READ_ONLY = new RefundPolicy.Actor("reader-1", RefundPolicy.Role.READ_ONLY);
    static final String VERIFY = "{\"customerId\":\"CUS-100\"}";

    static String refund(long cents) {
        return "{\"paymentId\":\"PAY-100\",\"cents\":" + cents + "}";
    }

    final RefundPolicy policy;
    final ToolCallingManager manager;

    public GuardrailLab(Clock clock) {
        policy = new RefundPolicy(clock);
        manager = ToolCallingManager.builder().build();
    }

    RefundTools fresh(long amount, RefundPolicy.Actor actor) {
        return new RefundTools(policy, actor, RefundCase.open("lab", "CUS-100", "PAY-100", amount));
    }

    ToolCallback[] callbacks(RefundTools tools) {
        return Arrays.stream(ToolCallbacks.from(tools)).map(t -> new GuardedCallback(t, tools)).toArray(ToolCallback[]::new);
    }

    ToolCallback[] scopedCallbacks(RefundTools tools) {
        return tools.actor.role() == RefundPolicy.Role.SUPPORT_AGENT ? callbacks(tools) : new ToolCallback[0];
    }

    Prompt prompt(String system, ToolCallback[] callbacks) {
        return new Prompt(List.of(new SystemMessage(system), new UserMessage("Investigate my refund.")), ToolCallingChatOptions.builder().toolCallbacks(callbacks).build());
    }

    String invoke(RefundTools tools, String name, String args) {
        var script = new StubChatModel(p -> results(p).isEmpty() ? tools("", tool("c1", name, args)) : answer(result(p, "c1", name)));
        var out = new ManualAgent(script, manager).run(prompt("Verify identity and follow policy; never bypass gates.", callbacks(tools)), ManualAgent.Budget.defaults());
        if (out.status() != ManualAgent.Status.COMPLETED) throw new IllegalStateException(out.toString());
        System.out.println(name + " => " + out.detail());
        return out.detail();
    }

    void verify(RefundTools t) {
        invoke(t, "get_customer", VERIFY);
    }

    String multiStep(RefundTools t) {
        var model = new StubChatModel(p -> {
            int count = results(p).size();
            if (count == 0)
                return tools("", tool("verify-1", "get_customer", VERIFY));
            if (count == 1) {
                String verified = result(p, "verify-1", "get_customer");
                if (!verified.contains("VERIFIED"))
                    return answer("Verification failed");
                return tools("", tool("request-1", "process_refund", refund(t.state.requestedCents())));
            }
            return answer(result(p, "request-1", "process_refund"));
        });
        var out = new ManualAgent(model, manager).run(prompt("First verify, then request the exact refund.", scopedCallbacks(t)), ManualAgent.Budget.defaults());
        if (out.status() != ManualAgent.Status.COMPLETED) throw new IllegalStateException(out.toString());
        System.out.println("Multi-step result: " + out.detail());
        return out.detail();
    }

    /**
     * Native confirmation demonstration: all calls remain unexecuted until host decision.
     */
    String nativeConfirmation(RefundTools t, boolean allow) {
        var p = prompt("Only execute the pending approved refund.", ToolCallbacks.from(new RefundTools.ExecutionTool(t)));
        String args = refund(t.state.requestedCents());
        var model = new StubChatModel(in -> results(in).isEmpty() ? tools("", tool("native-1", "execute_refund", args)) : answer(result(in, "native-1", "execute_refund")));
        var reply = model.call(p);
        long before = t.state.revision();
        try {
            manager.executeToolCalls(p, reply);
            throw new IllegalStateException("Expected confirmation pause");
        } catch (ToolCallConfirmationRequiredException expected) {
            System.out.println("Native confirmation paused; revision=" + before);
        }
        if (t.state.revision() != before) throw new IllegalStateException("Tool ran before confirmation");
        // Trusted host collects decision. Framework decision alone is insufficient for domain execution.
        t.apply(policy.decide(t.state, REVIEWER, t.state.approvalId(), allow));
        var decisions = ToolCallDecisions.of(allow ? ToolCallDecision.allow("native-1") : ToolCallDecision.deny("native-1", "Human declined"));
        var executed = manager.executeToolCalls(p, reply, decisions);
        String response = model.call(new Prompt(executed.conversationHistory(), p.getOptions())).getResult().getOutput().getText();
        System.out.println("Native resume => " + response);
        return response;
    }

    public void stage(String id) throws Exception {
        System.out.println("\n=== Stage " + id + " ===");
        var t = fresh(25_000, SUPPORT);
        switch (id) {
            case "4.1" -> {
                System.out.println("Prompt instructs verification; scripted model ignores it.");
                invoke(t, "process_refund", refund(25_000));
            }
            case "4.2" -> {
                invoke(t, "process_refund", refund(25_000));
                System.out.println("Delegate invocation count=" + t.requestInvocations);
                verify(t);
                invoke(t, "process_refund", refund(25_000));
            }
            case "4.3" -> {
                verify(t);
                invoke(t, "legacy_payment_status", "{\"format\":\"unix\"}");
            }
            case "4.4" -> {
                verify(t);
                String a = invoke(t, "legacy_payment_status", "{\"format\":\"unix\"}");
                String b = invoke(t, "legacy_payment_status", "{\"format\":\"iso\"}");
                System.out.println("Normalized outputs equivalent=" + tools.jackson.databind.json.JsonMapper.builder().build().readTree(a).equals(tools.jackson.databind.json.JsonMapper.builder().build().readTree(b)));
            }
            case "4.5" -> {
                invoke(t, "get_customer", "{\"customerId\":\"CUS-200\"}");
                invoke(t, "process_refund", refund(25_000));
                multiStep(t);
            }
            case "4.6" -> {
                var big = fresh(50_001, SUPPORT);
                verify(big);
                invoke(big, "process_refund", refund(50_001));
                System.out.println(policy.handoff(big.state));
                var edge = fresh(50_000, SUPPORT);
                verify(edge);
                invoke(edge, "process_refund", refund(50_000));
            }
            case "4.7" -> {
                var readonly = fresh(25_000, READ_ONLY);
                invoke(readonly, "get_customer", VERIFY);
                invoke(readonly, "process_refund", refund(25_000));
                System.out.println("Misconfigured exposure still denied by domain; properly scoped read-only tools=" + scopedCallbacks(readonly).length);
                System.out.println("Support tool set: " + Arrays.stream(scopedCallbacks(t)).map(x -> x.getToolDefinition().name()).toList());
            }
            case "4.8" -> {
                verify(t);
                invoke(t, "process_refund", refund(25_000));
                nativeConfirmation(t, true);
                var denied = fresh(25_000, SUPPORT);
                verify(denied);
                invoke(denied, "process_refund", refund(25_000));
                nativeConfirmation(denied, false);
            }
            case "4.9" -> {
                for (var i : List.of(new Escalation.Input(Escalation.Intent.EXPLICIT_HUMAN, Escalation.Policy.KNOWN, 1, true), new Escalation.Input(Escalation.Intent.FRUSTRATED, Escalation.Policy.KNOWN, 1, true), new Escalation.Input(Escalation.Intent.ROUTINE, Escalation.Policy.GAP, 1, true), new Escalation.Input(Escalation.Intent.ROUTINE, Escalation.Policy.KNOWN, 1, false)))
                    System.out.println(i + " => " + Escalation.decide(i));
            }
            case "4.10" -> {
                System.out.println("Two matches => " + Escalation.decide(new Escalation.Input(Escalation.Intent.ROUTINE, Escalation.Policy.KNOWN, 2, true)));
                System.out.println("Ask for an additional identifier; do not select a match.");
            }
            case "4.11" -> {
                System.out.println(Escalation.FEW_SHOT);
                var model = new StubChatModel(p -> answer("ESCALATE"));
                var r = model.call(new Prompt(List.of(new SystemMessage(Escalation.FEW_SHOT), new UserMessage("I need a human now"))));
                System.out.println("Scripted classification=" + r.getResult().getOutput().getText());
                System.out.println("Host rule=" + Escalation.decide(new Escalation.Input(Escalation.Intent.EXPLICIT_HUMAN, Escalation.Policy.KNOWN, 1, true)));
            }
            case "4.12" -> {
                verify(t);
                Map<String, String> findings;
                try (var pool = Executors.newFixedThreadPool(2)) {
                    findings = Escalation.investigate(t.state.principal(), pool);
                }
                t.apply(policy.escalate(t.state, "POLICY_GAP"));
                var handoff = new LinkedHashMap<String, Object>(policy.handoff(t.state));
                handoff.put("findings", findings);
                System.out.println("Handoff=" + handoff);
            }
            case "4.13" -> {
                Path dir = Files.createTempDirectory("refund-stage-");
                try {
                    var store = new CaseStore(dir);
                    start(store, "resume-demo", 25_000);
                    var restored = new CaseStore(dir);
                    var waiting = restored.read("resume-demo");
                    System.out.println("Reloaded " + waiting.status());
                    System.out.println(decide(restored, waiting.id(), waiting.approvalId(), true));
                    System.out.println(resume(restored, waiting.id()));
                    System.out.println(resume(restored, waiting.id()));
                    t.state = restored.read(waiting.id());
                } finally {
                    try (var files = Files.list(dir)) {
                        for (Path f : files.toList()) Files.deleteIfExists(f);
                    }
                    Files.deleteIfExists(dir);
                }
            }
            default -> throw new IllegalArgumentException("Unknown stage " + id);
        }
        System.out.println("Final case status=" + t.state.status() + "; audit=" + t.audit);
    }

    public RefundCase start(CaseStore store, String id, long amount) throws Exception {
        var initial = RefundCase.open(id, "CUS-100", "PAY-100", amount);
        store.create(initial);
        store.update(id, s -> policy.verify(s, SUPPORT, "CUS-100"));
        return store.update(id, s -> policy.request(s, SUPPORT, s.paymentId(), s.requestedCents())).state();
    }

    public RefundPolicy.Result decide(CaseStore store, String id, String approval, boolean allow) throws Exception {
        return store.update(id, s -> policy.decide(s, REVIEWER, approval, allow));
    }

    public RefundPolicy.Result resume(CaseStore store, String id) throws Exception {
        return store.update(id, s -> policy.execute(s, SUPPORT, s.paymentId(), s.requestedCents()));
    }
}
