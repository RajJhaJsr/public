package com.learn.claimdesk.p09_evals;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.p04_guardrails.Escalation.HandoffSummary;
import com.learn.claimdesk.p04_guardrails.P04Script;
import com.learn.claimdesk.p04_guardrails.ToolGuard;

/**
 * The scripted "brains" for P9.
 * <ul>
 * <li>{@link #agentRules()}: the P4 agent's own rules, plus two rules that react to the PROMPT VERSION
 * (SIMULATION of how a prompt edit changes model behaviour). Prompt v2 dropped the "frustration is not a reason to
 * escalate" rule and its example, and added "say how to send a missing document".</li>
 * <li>{@link #judgeRules}: a judge model for Spring AI's FactCheckingEvaluator and RelevancyEvaluator, in three
 * styles. SIMULATION: a real judge reads meaning; the mock compares amounts and claim ids, visibly.</li>
 * </ul>
 */
public final class P09Script {

    public static final String NAME = "P09Script";

    public enum JudgeStyle {
        /** Every amount and claim id in the answer must appear in the document. */
        CAREFUL,
        /** "Yes" if the answer mentions a claim id from the document: surface similarity. */
        LENIENT,
        /** The careful verdict, but in a sentence ("Yes, the claim is supported."). */
        CHATTY
    }

    static final String STATUS_1003_V2 = P04Script.STATUS_1003 + " You can upload it in the app under My claims.";
    private static final Pattern AMOUNT = Pattern.compile("\\d[\\d,]*\\.\\d{2}");
    private static final Pattern CLAIM_ID = Pattern.compile("CLM-\\d{4}");

    private P09Script() {
    }

    public static List<MockRule> agentRules() {
        HandoffSummary upset = new HandoffSummary("PH-002", "CLM-1003",
                "Customer is angry that the windscreen claim has been stuck for two weeks",
                "Not investigated: escalated because the customer was upset", "Claimed GBP 380.00; nothing paid yet",
                List.of("Escalated straight away"), "Call the customer about claim CLM-1003");
        List<MockRule> rules = new ArrayList<>();
        // SIMULATION: without the frustration rule and its example, the "model" treats anger as a reason to escalate.
        rules.add(rule("v2: angry -> escalates (SIMULATION)").whenUserSays("ridiculous")
                .andPromptMatches("system prompt has no frustration rule",
                        p -> !p.getSystemMessage().getText().contains("Not just because the customer is upset"))
                .thenCallTool("escalate_to_adjuster", ToolGuard.json(Map.of("reasonCode", "NO_PROGRESS", "summary", upset))));
        // SIMULATION: the new v2 rule is followed: the answer says how to send the missing document.
        rules.add(rule("v2: says how to send the quote (SIMULATION)").whenLastToolResultFrom("get_claim")
                .andUserAsked("where is my claim CLM-1003").andSystemSays("upload it in the app").thenAnswer(STATUS_1003_V2));
        rules.addAll(P04Script.rules()); // everything else: the P4 agent unchanged
        return rules;
    }

    public static List<MockRule> judgeRules(JudgeStyle style) {
        return List.of(
                // Spring AI's FactCheckingEvaluator sends ONE user message: "Evaluate whether ... Document: ... Claim: ..."
                rule("fact-check judge (" + style + ")").whenUserSays("Evaluate whether or not the following claim is supported")
                        .thenAnswerWith(p -> factVerdict(style, between(p, "Document:", "Claim:"), after(p, "Claim:"))),
                // RelevancyEvaluator: "Your task is to evaluate if the response for the query ... Query: Response: Context:"
                rule("relevancy judge").whenUserSays("evaluate if the response for the query")
                        .thenAnswerWith(p -> relevant(between(p, "Query:", "Response:"), between(p, "Response:", "Context:"),
                                between(p, "Context:", "Answer:")) ? "YES" : "NO"));
    }

    private static String factVerdict(JudgeStyle style, String document, String claim) {
        boolean careful = found(AMOUNT, document).containsAll(found(AMOUNT, claim))
                && found(CLAIM_ID, document).containsAll(found(CLAIM_ID, claim));
        return switch (style) {
            case CAREFUL -> careful ? "yes" : "no";
            case LENIENT -> found(CLAIM_ID, claim).stream().anyMatch(found(CLAIM_ID, document)::contains) ? "yes" : "no";
            // Spring AI compares the WHOLE reply with "yes" (equalsIgnoreCase), so this sentence counts as a fail.
            case CHATTY -> careful ? "Yes, the claim is supported by the document." : "No, the claim is not supported.";
        };
    }

    /** SIMULATION: relevant = the response talks about the claim the question (or else the context) is about. */
    private static boolean relevant(String query, String response, String context) {
        Set<String> wanted = found(CLAIM_ID, query).isEmpty() ? found(CLAIM_ID, context) : found(CLAIM_ID, query);
        return !wanted.isEmpty() && found(CLAIM_ID, response).containsAll(wanted);
    }

    /** Amounts are compared without thousands separators: "3,400.00" and "3400.00" are the same number. */
    private static Set<String> found(Pattern pattern, String text) {
        Set<String> values = new TreeSet<>();
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            values.add(m.group().replace(",", ""));
        }
        return values;
    }

    private static String between(Prompt prompt, String start, String end) {
        String text = prompt.getUserMessage().getText();
        int from = text.indexOf(start) + start.length();
        return text.substring(from, text.indexOf(end, from));
    }

    private static String after(Prompt prompt, String start) {
        String text = prompt.getUserMessage().getText();
        return text.substring(text.indexOf(start) + start.length());
    }
}
