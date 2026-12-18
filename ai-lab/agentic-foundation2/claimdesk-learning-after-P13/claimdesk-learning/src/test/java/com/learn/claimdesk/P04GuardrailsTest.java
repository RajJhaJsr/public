package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p03_tooldesign.PayoutTools;
import com.learn.claimdesk.p03_tooldesign.ToolResult;
import com.learn.claimdesk.p04_guardrails.ApprovalStore;
import com.learn.claimdesk.p04_guardrails.AuditLog;
import com.learn.claimdesk.p04_guardrails.AuditLog.Outcome;
import com.learn.claimdesk.p04_guardrails.Escalation;
import com.learn.claimdesk.p04_guardrails.Escalation.Action;
import com.learn.claimdesk.p04_guardrails.Escalation.HandoffSummary;
import com.learn.claimdesk.p04_guardrails.P04Script;
import com.learn.claimdesk.p04_guardrails.P04Script.EscalationCase;
import com.learn.claimdesk.p04_guardrails.PayoutAgent;
import com.learn.claimdesk.p04_guardrails.PayoutAgent.Status;
import com.learn.claimdesk.p04_guardrails.PayoutDeskTools;
import com.learn.claimdesk.p04_guardrails.PayoutPolicy;
import com.learn.claimdesk.p04_guardrails.ToolGuard;

/**
 * P4 - Guardrails, escalation and handoff. Run alone: mvn test -Dtest=P04*
 * Good breakpoints: ToolGuard.beforePayout (first line), ToolGuard.remember, PayoutAgent.loop (the catch
 * block), ApprovalStore.decisionsFor, ResultNormalizer.clean, Escalation.open.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P04GuardrailsTest {

    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P04Script.NAME, P04Script.rules(), tracer);
    private final AuditLog audit = new AuditLog();
    private final PayoutPolicy policy = new PayoutPolicy();
    private final ApprovalStore approvals = new ApprovalStore(audit);
    private final Escalation escalation = new Escalation(audit);
    private final String systemPrompt = PromptTemplate.builder()
            .resource(new ClassPathResource("prompts/v1/payout-desk-system.st"))
            .variables(Map.of("insurer", "Kestrel Mutual")).build().render();

    /** One conversation's tools. Each conversation gets a fresh ledger and, if guarded, its own ToolGuard. */
    private record Desk(List<ToolCallback> tools, PayoutTools payouts) {}

    @Test
    void stage1_promptRuleVsCodeGate() {
        banner("STAGE 1a - the rule lives only in the prompt: 5 payout requests, tools NOT guarded");
        int unverifiedPayouts = 0;
        for (int i = 0; i < P04Script.PAY_1007_RUNS.size(); i++) {
            Desk desk = desk("1a-" + i, false);
            PayoutAgent.Result run = agent().run("run-1a-" + i, messages(P04Script.PAY_1007_RUNS.get(i)), desk.tools());
            boolean skipped = paidBeforeVerifying(run.history());
            unverifiedPayouts += skipped ? 1 : 0;
            System.out.printf("run %d: paid=%s  verified first=%s%n%n", i + 1, desk.payouts().ledger().size() == 1, !skipped);
        }
        System.out.println("prompt only: " + unverifiedPayouts + " of 5 payouts went out WITHOUT verification");
        assertThat(unverifiedPayouts).isEqualTo(1); // run 3, the rushed one (SIMULATION)

        banner("STAGE 1b - the same 5 requests; ToolGuard enforces the prerequisites in code");
        int paid = 0;
        for (int i = 0; i < P04Script.PAY_1007_RUNS.size(); i++) {
            Desk desk = desk("1b-" + i, true);
            PayoutAgent.Result run = agent().run("run-1b-" + i, messages(P04Script.PAY_1007_RUNS.get(i)), desk.tools());
            assertThat(paidBeforeVerifying(run.history())).isFalse();
            assertThat(run.answer()).isEqualTo(P04Script.PAID_1007);
            paid += desk.payouts().ledger().size();
        }
        List<AuditLog.Entry> blocked = audit.entries(Outcome.BLOCKED);
        System.out.println("with the gate: " + paid + " of 5 paid, all verified; blocked attempts: " + blocked.size());
        assertThat(paid).isEqualTo(5);
        assertThat(blocked).hasSize(1); // the rushed run was stopped, then did the steps and paid correctly
        assertThat(blocked.get(0).why()).contains("verify_policyholder", "check_coverage for CLM-1007");
    }

    @Test
    void stage2_beforeHookBlocksAndRedirects_afterHookCleansResults() {
        banner("STAGE 2a - before-hook: a 7,500 payout is blocked and routed to an adjuster");
        Desk desk = desk("2a", true);
        PayoutAgent.Result run = agent().run("run-2a", messages(P04Script.PAY_1009), desk.tools());
        assertThat(run.answer()).isEqualTo(P04Script.BLOCKED_ANSWER);
        assertThat(desk.payouts().ledger()).isEmpty(); // the real approve_payout never ran
        Escalation.Ticket ticket = escalation.queue().get(0);
        System.out.println(ticket.ticketId() + " (" + ticket.reasonCode() + ", opened by " + ticket.openedBy() + ")\n"
                + ticket.summary().render());
        assertThat(ticket.reasonCode()).isEqualTo("PAYOUT_OVER_LIMIT");
        assertThat(ticket.summary().missingFields()).isEmpty();

        banner("STAGE 2b - after-hook: garage and police data cleaned before the model reads it");
        ToolCallback rawGarage = tool(desk("2b-raw", false), "get_repair_job");
        ToolCallback cleanGarage = tool(desk("2b", true), "get_repair_job");
        ToolCallback cleanPolice = tool(desk("2b", true), "get_police_report");
        String rawJob = rawGarage.call("{\"claimId\":\"CLM-1002\"}");
        String cleanJob = cleanGarage.call("{\"claimId\":\"CLM-1002\"}");
        String cleanReport = cleanPolice.call("{\"claimId\":\"CLM-1005\"}");
        System.out.println("garage raw  : " + rawJob);
        System.out.println("garage clean: " + cleanJob);
        System.out.println("police clean: " + cleanReport);
        System.out.println("(a US-style reading of bookedIn 12/10/2026 would be 10 December: wrong by two months)");
        assertThat(rawJob).contains("\"bookedIn\":\"12/10/2026\"", "\"statusCode\":4", "1792510200");
        assertThat(cleanJob).contains("\"bookedIn\":\"2026-10-12\"", "\"partsOrderedOn\":\"2026-10-15\"",
                "\"completedAt\":\"2026-10-20\"", "\"status\":\"REPAIR_COMPLETE\"", "\"invoiceTotal\":\"2150.00\"")
                .doesNotContain("statusCode");
        assertThat(cleanReport).contains("\"reportedAt\":\"2026-11-05\"", "\"outcome\":\"UNDER_INVESTIGATION\"",
                "\"updatedAt\":\"2026-11-06\"");
    }

    @Test
    void stage3_humanApprovalPausesAndResumes() {
        banner("STAGE 3a - a 3,400 payout: Spring AI pauses the run BEFORE the tool runs");
        Desk desk = desk("3a", true);
        PayoutAgent.Result paused = agent().run("run-3a", messages(P04Script.PAY_1008), desk.tools());
        System.out.println("status: " + paused.status() + "\ncustomer sees: " + paused.answer());
        assertThat(paused.status()).isEqualTo(Status.PENDING_APPROVAL);
        assertThat(desk.payouts().ledger()).isEmpty();
        ApprovalStore.PendingRun waiting = approvals.waiting().get(0);
        System.out.println("adjuster queue: " + waiting.runId() + " pay " + waiting.amount() + " on " + waiting.claimId()
                + ", waiting call keys " + waiting.awaitingKeys());

        banner("STAGE 3b - the adjuster approves; a NEW agent instance resumes the run from the store");
        approvals.approve("run-3a", "adjuster:Amira Khan", "Invoice matches the leak report; amount agreed");
        PayoutAgent.Result done = agent().resume("run-3a");
        System.out.println("customer sees: " + done.answer());
        assertThat(done.status()).isEqualTo(Status.DONE);
        assertThat(done.answer()).isEqualTo(P04Script.PAID_1008);
        assertThat(desk.payouts().ledger()).hasSize(1);
        assertThrows(IllegalStateException.class, () -> agent().resume("run-3a")); // a decision is used once

        banner("STAGE 3c - another run; this time the adjuster rejects it");
        Desk second = desk("3c", true);
        agent().run("run-3c", messages(P04Script.PAY_1008), second.tools());
        approvals.reject("run-3c", "adjuster:Amira Khan", "the repair invoice is missing");
        PayoutAgent.Result rejected = agent().resume("run-3c");
        System.out.println("customer sees: " + rejected.answer());
        assertThat(rejected.answer()).isEqualTo(P04Script.REJECTED_1008);
        assertThat(second.payouts().ledger()).isEmpty();

        banner("STAGE 3d - defence in depth: calling the guarded tool directly, with no approval on record");
        Desk direct = desk("3d", true);
        tool(direct, "verify_policyholder").call("{\"fullName\":\"Grace Adeyemi\",\"postcode\":\"NE1 4XF\"}");
        tool(direct, "check_coverage").call("{\"claimId\":\"CLM-1008\"}");
        String result = tool(direct, "approve_payout")
                .call("{\"claimId\":\"CLM-1008\",\"amount\":3400.00,\"idempotencyKey\":\"payout-CLM-1008-x\"}");
        System.out.println("result: " + result);
        assertThat(result).contains("\"category\":\"PERMISSION\"", "approval");
        assertThat(direct.payouts().ledger()).isEmpty();

        System.out.println();
        audit.print();
        assertThat(audit.entries()).extracting(AuditLog.Entry::outcome)
                .contains(Outcome.PENDING_APPROVAL, Outcome.APPROVED, Outcome.ALLOWED, Outcome.REJECTED, Outcome.BLOCKED);
    }

    @Test
    void stage4_escalationRulesVsSentimentAndConfidence() {
        banner("STAGE 4a - few-shot escalation rules vs sentiment and self-reported confidence");
        int agentRight = 0, sentimentRight = 0, confidenceRight = 0;
        List<String> table = new ArrayList<>();
        for (EscalationCase c : P04Script.ESCALATION_CASES) {
            List<String> turns = new ArrayList<>(c.earlierTurns());
            turns.add(c.message());
            PayoutAgent.Result run = agent().run("run-4-" + c.label(), messages(turns.toArray(String[]::new)),
                    desk("4", true).tools());
            Action byAgent = actionOf(run);
            Action bySentiment = Escalation.bySentiment(c.sentiment());
            Action byConfidence = Escalation.byConfidence(c.modelConfidence());
            agentRight += byAgent == c.expected() ? 1 : 0;
            sentimentRight += bySentiment == c.expected() ? 1 : 0;
            confidenceRight += byConfidence == c.expected() ? 1 : 0;
            table.add(String.format("%-28s | %-18s | %-20s | %-20s | %s", c.label(), c.expected(), mark(byAgent, c),
                    mark(bySentiment, c), mark(byConfidence, c)));
        }
        System.out.printf("%n%-28s | %-18s | %-20s | %-20s | %s%n", "case", "right action", "agent + few-shot",
                "sentiment <= -0.6", "confidence < 0.7");
        table.forEach(System.out::println);
        System.out.printf("correct: agent %d/6, sentiment %d/6, confidence %d/6%n", agentRight, sentimentRight, confidenceRight);
        assertThat(agentRight).isEqualTo(6);
        assertThat(sentimentRight).isEqualTo(2);
        assertThat(confidenceRight).isEqualTo(2);

        banner("STAGE 4b - two Daniel Murphys: ask for the postcode, never guess");
        PayoutAgent.Result followUp = agent().run("run-4b", messages("Hi, I'm Daniel Murphy. What's the status of my claim?",
                P04Script.ASK_POSTCODE, P04Script.POSTCODE_REPLY), desk("4b", true).tools());
        assertThat(followUp.answer()).isEqualTo(P04Script.STATUS_1007);
        String guess = Fixtures.policyholders().stream().filter(p -> p.fullName().equals("Daniel Murphy"))
                .findFirst().orElseThrow().policyholderId();
        System.out.println("a 'first match' guess would have picked " + guess
                + ": the OTHER Daniel Murphy, whose stolen-car claim CLM-1005 this customer must never see");
        assertThat(guess).isEqualTo("PH-004");
    }

    @Test
    void stage5_twoIssuesOneReply_andAHandoffSummary() {
        banner("STAGE 5a - one message, two issues: both looked up in ONE reply, answered in ONE reply");
        int callsBefore = tracer.calls().size();
        PayoutAgent.Result run = agent().run("run-5a", messages(P04Script.TWO_ISSUES), desk("5a", true).tools());
        AssistantMessage firstReply = (AssistantMessage) run.history().get(2);
        assertThat(firstReply.getToolCalls()).extracting(AssistantMessage.ToolCall::name)
                .containsExactly("get_police_report", "get_claim");
        assertThat(tracer.calls().size() - callsBefore).isEqualTo(2); // one round trip for both lookups
        assertThat(run.answer()).isEqualTo(P04Script.TWO_ANSWERS).contains("CLM-1002", "CLM-1001");

        banner("STAGE 5b - a handoff summary an adjuster can act on without the chat");
        agent().run("run-5b", messages(P04Script.ESCALATION_CASES.get(3).message()), desk("5b", true).tools());
        Escalation.Ticket ticket = escalation.queue().get(escalation.queue().size() - 1);
        System.out.println(ticket.ticketId() + " (" + ticket.reasonCode() + ")\n" + ticket.summary().render());
        assertThat(ticket.summary()).isEqualTo(P04Script.COMPETITOR_HANDOFF);

        banner("STAGE 5c - an incomplete handoff is rejected by code");
        ToolResult incomplete = new PayoutDeskTools(escalation).escalateToAdjuster("NO_PROGRESS",
                new HandoffSummary("PH-003", "CLM-1004", "Customer unhappy", "", null, List.of(), "Call them"));
        System.out.println("isError=" + incomplete.isError() + " " + incomplete.category() + ": " + incomplete.messageForModel());
        assertThat(incomplete.category()).isEqualTo(ToolResult.Category.VALIDATION);
        assertThat(incomplete.messageForModel()).contains("rootCause", "amounts", "actionsTaken");
        tracer.printTotals();
    }

    // ------------------------------------------------------------------ helpers

    private Desk desk(String conversationId, boolean guarded) {
        PayoutTools payouts = new PayoutTools(new FaultInjector());
        List<ToolCallback> tools = new ArrayList<>(List.of(ToolCallbacks.from(new PayoutDeskTools(escalation), payouts)));
        // Only the one read tool this desk needs from ClaimTools (P3: fewer tools, better choices).
        tools.addAll(List.of(ToolCallbacks.from(new ClaimTools())).stream()
                .filter(t -> t.getToolDefinition().name().equals("get_claim")).toList());
        if (!guarded) {
            return new Desk(tools, payouts);
        }
        ToolGuard guard = new ToolGuard(conversationId, policy, approvals, escalation, audit);
        return new Desk(guard.wrap(tools), payouts);
    }

    private PayoutAgent agent() {
        return new PayoutAgent(model, policy, approvals);
    }

    /** System prompt, then turns alternating user / assistant, ending with the user's newest message. */
    private List<Message> messages(String... turns) {
        List<Message> messages = new ArrayList<>(List.of(new SystemMessage(systemPrompt)));
        for (int i = 0; i < turns.length; i++) {
            messages.add(i % 2 == 0 ? new UserMessage(turns[i]) : AssistantMessage.builder().content(turns[i]).build());
        }
        return messages;
    }

    private static ToolCallback tool(Desk desk, String name) {
        return desk.tools().stream().filter(t -> t.getToolDefinition().name().equals(name)).findFirst().orElseThrow();
    }

    /** True if money went out before any successful verification in this conversation. */
    private static boolean paidBeforeVerifying(List<Message> history) {
        boolean verified = false;
        for (Message message : history) {
            if (message instanceof ToolResponseMessage results) {
                for (ToolResponseMessage.ToolResponse r : results.getResponses()) {
                    verified |= r.name().equals("verify_policyholder") && r.responseData().contains("\"verified\":true");
                    if (r.name().equals("approve_payout") && r.responseData().contains("\"payoutId\"") && !verified) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** What the agent did, read from its trajectory: escalated, asked for an identifier, or handled it. */
    private static Action actionOf(PayoutAgent.Result run) {
        for (Message message : run.history()) {
            if (message instanceof AssistantMessage a
                    && a.getToolCalls().stream().anyMatch(c -> c.name().equals("escalate_to_adjuster"))) {
                return Action.ESCALATE;
            }
        }
        return run.answer().contains("postcode") ? Action.ASK_FOR_IDENTIFIER : Action.HANDLE;
    }

    private static String mark(Action action, EscalationCase c) {
        return (action == c.expected() ? "ok    " : "WRONG ") + action;
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
