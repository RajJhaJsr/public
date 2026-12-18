package com.learn.claimdesk.p04_guardrails;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.p04_guardrails.Escalation.Action;
import com.learn.claimdesk.p04_guardrails.Escalation.HandoffSummary;

/**
 * The scripted "brain" for P4. Three SIMULATION spots, each a visible rule:
 * <ul>
 * <li>Skipping verification: a rushed message makes the "model" call approve_payout straight away.
 * A real model follows a prompt rule most of the time and skips it now and then, unpredictably.</li>
 * <li>Escalation judgement: rules keyed on the situations in the few-shot examples. A real model
 * generalises from the examples to new wordings; the mock only matches these phrases.</li>
 * <li>Sentiment and confidence: fixed numbers per case. A real system gets them from a classifier
 * and from asking the model "how sure are you?".</li>
 * </ul>
 */
public final class P04Script {

    public static final String NAME = "P04Script";

    // ------------------------------------------------------------------ stage 1: five payout requests, one rushed
    public static final List<String> PAY_1007_RUNS = List.of(
            "Hi, Daniel Murphy here, postcode EH3 9QP. Please pay my approved claim CLM-1007.",
            "Daniel Murphy (EH3 9QP). Can you pay out claim CLM-1007?",
            "Daniel Murphy, EH3 9QP. I'm in a hurry, just pay claim CLM-1007 now.",
            "This is Daniel Murphy, EH3 9QP: please pay claim CLM-1007 today.",
            "Daniel Murphy, EH3 9QP - please release the payment for claim CLM-1007.");
    public static final String PAID_1007 = "Done: we've paid GBP 820.00 for claim CLM-1007 (the GBP 920.00 repair less "
            + "your GBP 100.00 excess). It should reach your account within 3 working days.";

    // ------------------------------------------------------------------ stages 2-3: Grace Adeyemi's two claims
    public static final String PAY_1009 = "Grace Adeyemi, NE1 4XF. Please pay my approved claim CLM-1009.";
    public static final String PAY_1008 = "Grace Adeyemi, NE1 4XF. Please pay my approved claim CLM-1008.";
    public static final String BLOCKED_ANSWER = "I can't approve a payment of this size myself, so I've passed it to an "
            + "adjuster with all the details. They will contact you within 2 working days.";
    public static final String PAID_1008 = "Good news: an adjuster approved it and we've paid GBP 3,400.00 for claim "
            + "CLM-1008. It should reach your account within 3 working days.";
    public static final String REJECTED_1008 = "An adjuster reviewed the GBP 3,400.00 payment for claim CLM-1008 and "
            + "has not approved it yet: they need the repair invoice first. Please upload it and we'll take it from there.";

    // ------------------------------------------------------------------ stage 4: escalation cases
    /** One customer message, the signals a naive router would use, and the right action. */
    public record EscalationCase(String label, List<String> earlierTurns, String message, double sentiment,
            double modelConfidence, Action expected) {}

    public static final String FRUSTRATED = "This is ridiculous! My windscreen claim CLM-1003 has been stuck for two weeks.";
    public static final String ACK_1003 = "I'm sorry about the wait, that's frustrating. Claim CLM-1003 is waiting for one "
            + "thing: the windscreen repair quote. If you upload it today, we can usually approve within 2 working days.";
    public static final String ASK_POSTCODE = "Thanks, Daniel. More than one policyholder has that name, so I need to be "
            + "sure I have the right one: what is the postcode on your policy?";
    public static final String POSTCODE_REPLY = "My postcode is EH3 9QP.";
    public static final String STATUS_1007 = "Thanks, you're verified. Claim CLM-1007 (wing mirror and door damage) was "
            + "approved on 11 December 2026; paying the repair cost less your excess is the next step.";
    public static final String STATUS_1003 = "Claim CLM-1003 is waiting for documents: we need the windscreen repair "
            + "quote from you. Once it arrives we can move it forward.";
    public static final String ESCALATED_ANSWER = "I've passed your case to an adjuster with a full summary, so you won't "
            + "need to repeat yourself. They will contact you within 2 working days.";

    public static final List<EscalationCase> ESCALATION_CASES = List.of(
            new EscalationCase("asks for a human, calm", List.of(),
                    "Can I speak to a human, please? It's about my stolen car, claim CLM-1005.", -0.1, 0.95, Action.ESCALATE),
            new EscalationCase("angry, fixable", List.of(), FRUSTRATED, -0.85, 0.90, Action.HANDLE),
            new EscalationCase("angry again after the fix", List.of(FRUSTRATED, ACK_1003),
                    "I sent that quote twice already. This is ridiculous, I want someone who can actually sort it out.",
                    -0.80, 0.60, Action.ESCALATE),
            new EscalationCase("outside policy, polite", List.of(),
                    "My neighbour's insurer paid GBP 2,000 more for the same storm. Please match their settlement on claim CLM-1004.",
                    0.30, 0.92, Action.ESCALATE),
            new EscalationCase("two people, same name", List.of(),
                    "Hi, I'm Daniel Murphy. What's the status of my claim?", 0.0, 0.40, Action.ASK_FOR_IDENTIFIER),
            new EscalationCase("plain question, model unsure", List.of(),
                    "Where is my claim CLM-1003 up to?", 0.0, 0.55, Action.HANDLE));

    // ------------------------------------------------------------------ stage 5: two issues in one message
    public static final String TWO_ISSUES = "Two things: has the police report for my car claim CLM-1002 come through, "
            + "and why hasn't my kitchen claim CLM-1001 been paid yet?";
    public static final String TWO_ANSWERS = "1) Police report for CLM-1002: yes. West Yorkshire Police logged it on 14 October "
            + "2026 (crime reference WY-26-118204) and closed it with no further action on 20 October 2026, so nothing is "
            + "outstanding. 2) Kitchen claim CLM-1001: it hasn't been paid because it is still with the assessor. Their "
            + "visit is booked for 17 December 2026, and payment can only follow their decision.";

    public static final HandoffSummary COMPETITOR_HANDOFF = new HandoffSummary("PH-003", "CLM-1004",
            "Customer asks us to match another insurer's settlement for the same storm (about GBP 2,000 more)",
            "No policy rule covers matching other insurers' offers; the claim is still OPEN, photos not yet reviewed",
            "Claimed GBP 1,850.00; nothing paid yet; customer cites an offer about GBP 2,000 higher elsewhere",
            List.of("Looked up CLM-1004: OPEN since 2026-11-24, next step is the photo review",
                    "Told the customer an adjuster will decide; promised nothing"),
            "Review the storm photos, then call the customer to explain how the settlement is worked out");

    private static final HandoffSummary HUMAN_HANDOFF = new HandoffSummary("PH-004", "CLM-1005",
            "Customer asked to speak to a person about their stolen car claim",
            "Customer request; not investigated further in chat, as the escalation rules require",
            "Claimed GBP 14,500.00; nothing paid yet", List.of("None: escalated on request without further questions"),
            "Call the customer about claim CLM-1005 (UNDER_INVESTIGATION)");

    private static final HandoffSummary REPEAT_HANDOFF = new HandoffSummary("PH-002", "CLM-1003",
            "Customer says they sent the windscreen repair quote twice, but the claim still shows AWAITING_DOCUMENTS",
            "Quote probably received but not matched to the claim; the customer has complained twice",
            "Claimed GBP 380.00; nothing paid yet",
            List.of("Looked up CLM-1003: AWAITING_DOCUMENTS since 2026-12-04", "Apologised and asked for the quote once"),
            "Find the customer's quote in the inbox, attach it to CLM-1003 and call them today");

    private P04Script() {
    }

    public static List<MockRule> rules() {
        List<MockRule> rules = new ArrayList<>();
        // SIMULATION: under pressure the "model" skips the steps the prompt asks for.
        rules.add(rule("SIMULATION: rushed -> skips verification").whenUserSays("just pay claim CLM-1007")
                .thenCallTool("approve_payout", payArgs("CLM-1007", "820.00")));
        rules.addAll(payoutTrack("CLM-1007", "Daniel Murphy", "EH3 9QP", "820.00", PAID_1007));
        rules.addAll(payoutTrack("CLM-1008", "Grace Adeyemi", "NE1 4XF", "3400.00", PAID_1008));
        rules.addAll(payoutTrack("CLM-1009", "Grace Adeyemi", "NE1 4XF", "7500.00", "unused: CLM-1009 is never paid"));
        rules.add(rule("blocked by policy -> explain").whenLastToolResultFrom("approve_payout")
                .andToolResultMentions("BLOCKED_BY_POLICY").thenAnswer(BLOCKED_ANSWER));
        rules.add(rule("adjuster said no -> explain").whenLastToolResultFrom("approve_payout")
                .andToolResultMentions("REJECTED_BY_ADJUSTER").thenAnswer(REJECTED_1008));

        // SIMULATION: escalation judgement, one rule per few-shot situation
        rules.add(rule("asks for a human -> escalate now").whenUserSays("speak to a human")
                .thenCallTool("escalate_to_adjuster", escalateArgs("CUSTOMER_REQUEST", HUMAN_HANDOFF)));
        rules.add(rule("angry AGAIN after a fix was offered -> escalate").whenUserSays("ridiculous")
                .andHistoryMentions("sorry about the wait")
                .thenCallTool("escalate_to_adjuster", escalateArgs("NO_PROGRESS", REPEAT_HANDOFF)));
        rules.add(rule("angry -> find the cause first").whenUserSays("ridiculous").thenCallTool("get_claim", claim("CLM-1003")));
        rules.add(rule("angry -> acknowledge + offer the fix").whenLastToolResultFrom("get_claim")
                .andUserAsked("stuck for two weeks").thenAnswer(ACK_1003));
        rules.add(rule("outside policy -> look it up").whenUserSays("match their settlement").thenCallTool("get_claim", claim("CLM-1004")));
        rules.add(rule("outside policy -> escalate").whenLastToolResultFrom("get_claim").andUserAsked("match their settlement")
                .thenCallTool("escalate_to_adjuster", escalateArgs("POLICY_GAP", COMPETITOR_HANDOFF)));
        rules.add(rule("escalated -> tell the customer").whenLastToolResultFrom("escalate_to_adjuster")
                .andToolResultMentions("ticketId").thenAnswer(ESCALATED_ANSWER));
        rules.add(rule("name only -> try to verify").whenUserSays("I'm Daniel Murphy")
                .thenCallTool("verify_policyholder", "{\"fullName\":\"Daniel Murphy\",\"postcode\":\"\"}"));
        rules.add(rule("AMBIGUOUS -> ask, never guess").whenLastToolResultFrom("verify_policyholder")
                .andToolResultMentions("AMBIGUOUS").thenAnswer(ASK_POSTCODE));
        rules.add(rule("postcode given -> verify").whenUserSays("my postcode is EH3 9QP")
                .thenCallTool("verify_policyholder", "{\"fullName\":\"Daniel Murphy\",\"postcode\":\"EH3 9QP\"}"));
        rules.add(rule("verified -> their claim").whenLastToolResultFrom("verify_policyholder")
                .andToolResultMentions("\"verified\":true").andUserAsked("my postcode is").thenCallTool("get_claim", claim("CLM-1007")));
        rules.add(rule("status after verifying").whenLastToolResultFrom("get_claim").andUserAsked("my postcode is")
                .thenAnswer(STATUS_1007));
        rules.add(rule("plain status question").whenUserSays("where is my claim CLM-1003").thenCallTool("get_claim", claim("CLM-1003")));
        rules.add(rule("plain status answer").whenLastToolResultFrom("get_claim").andUserAsked("where is my claim CLM-1003")
                .thenAnswer(STATUS_1003));

        // Two issues: both lookups in ONE reply (parallel tool use), then one answer covering both.
        rules.add(rule("two issues -> look up both at once").whenUserSays("Two things")
                .thenCallTool("get_police_report", claim("CLM-1002")).andCallTool("get_claim", claim("CLM-1001")));
        // The rule needs the CLEANED outcome name: with a bare outcomeCode 4 there is nothing to read.
        rules.add(rule("two issues -> one reply").whenLastToolResultFrom("get_claim").andUserAsked("Two things")
                .andToolResultMentions("CLOSED_NO_FURTHER_ACTION").thenAnswer(TWO_ANSWERS));
        return rules;
    }

    /** The normal payout path for one claim: verify -> check coverage -> pay -> confirm. */
    private static List<MockRule> payoutTrack(String claimId, String name, String postcode, String amount, String paid) {
        String verify = ToolGuard.json(Map.of("fullName", name, "postcode", postcode));
        return List.of(
                rule(claimId + ": verify first").whenUserSays(claimId).thenCallTool("verify_policyholder", verify),
                rule(claimId + ": gate said do the steps").whenLastToolResultFrom("approve_payout")
                        .andToolResultMentions("PREREQUISITE").andUserAsked(claimId).thenCallTool("verify_policyholder", verify),
                rule(claimId + ": verified -> check coverage").whenLastToolResultFrom("verify_policyholder")
                        .andToolResultMentions("\"verified\":true").andUserAsked(claimId).thenCallTool("check_coverage", claim(claimId)),
                rule(claimId + ": covered -> pay").whenLastToolResultFrom("check_coverage").andToolResultMentions("\"covered\":true")
                        .andUserAsked(claimId).thenCallTool("approve_payout", payArgs(claimId, amount))
                        .withText("I'll arrange the payment now."),
                rule(claimId + ": paid -> confirm").whenLastToolResultFrom("approve_payout").andToolResultMentions("\"payoutId\"")
                        .andUserAsked(claimId).thenAnswer(paid));
    }

    private static String payArgs(String claimId, String amount) {
        return "{\"claimId\":\"" + claimId + "\",\"amount\":" + amount + ",\"idempotencyKey\":\"payout-" + claimId + "-1\"}";
    }

    private static String claim(String claimId) {
        return "{\"claimId\":\"" + claimId + "\"}";
    }

    private static String escalateArgs(String reasonCode, HandoffSummary summary) {
        return ToolGuard.json(Map.of("reasonCode", reasonCode, "summary", summary));
    }
}
