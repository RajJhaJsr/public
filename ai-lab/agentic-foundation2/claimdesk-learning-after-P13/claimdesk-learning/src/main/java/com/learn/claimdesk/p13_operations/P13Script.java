package com.learn.claimdesk.p13_operations;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.core.MockRule.ToolCallSpec;

/**
 * The scripted "brains" of the P13 agents. Every reply is worked out from the prompt (the claim facts, the tool
 * results, the document text), so the same rules serve all ten claims. SIMULATION spots:
 * <ul>
 * <li>Triage calls a claim HIGH when it is over 5,000 or under investigation. A real cheap model makes this call
 * from the text; you would check it against an eval set (P9) before trusting it to route.</li>
 * <li>The extractor answers in prose to a vague prompt and in the exact format to a precise one, as real models
 * tend to. That is why a sample goes through the normal API before the batch.</li>
 * </ul>
 */
public final class P13Script {

    public static final String NAME = "P13Script";

    private static final Pattern CLAIM = Pattern.compile("Claim (CLM-\\d+)");
    private static final Pattern HOLDER = Pattern.compile("policyholder (PH-\\d+)");
    private static final Pattern AMOUNT = Pattern.compile("amount (\\d+)");
    private static final Pattern MONEY = Pattern.compile("([0-9][0-9,]*\\.[0-9]{1,2})");

    private P13Script() {
    }

    public static List<MockRule> rules() {
        List<MockRule> rules = new ArrayList<>();
        rules.add(rule("triage: LOW or HIGH (SIMULATION)").andSystemSays("ROLE: triage").thenAnswerWith(P13Script::triage));

        String coverage = "ROLE: coverage";
        rules.add(rule("coverage: report the check").andSystemSays(coverage).whenLastToolResultFrom("check_coverage")
                .thenAnswerWith(p -> "Coverage: " + field(lastResult(p), "covered") + ", payable "
                        + field(lastResult(p), "payable") + " after excess " + field(lastResult(p), "deductible") + "."));
        rules.add(rule("coverage: check it").andSystemSays(coverage)
                .thenCallToolPickedBy(p -> new ToolCallSpec("check_coverage", "{\"claimId\":\"" + find(CLAIM, p) + "\"}")));

        String history = "ROLE: history";
        rules.add(rule("history: summarise both lists").andSystemSays(history).whenLastToolResultFrom("list_payouts")
                .thenAnswerWith(p -> "History: " + count(p, 0) + " earlier claims, " + count(p, 1) + " payouts on record."));
        rules.add(rule("history: then the payouts").andSystemSays(history).whenLastToolResultFrom("list_prior_claims")
                .thenCallToolPickedBy(p -> new ToolCallSpec("list_payouts", "{\"policyholderId\":\"" + find(HOLDER, p) + "\"}")));
        rules.add(rule("history: prior claims first").andSystemSays(history)
                .thenCallToolPickedBy(p -> new ToolCallSpec("list_prior_claims", "{\"policyholderId\":\"" + find(HOLDER, p) + "\"}")));

        rules.add(rule("assessor: next step").andSystemSays("ROLE: assessor").thenAnswerWith(p -> text(p).contains("COMPLEXITY: HIGH")
                ? "NEXT STEP: refer " + find(CLAIM, p) + " to an investigator before any payout."
                : "NEXT STEP: " + find(CLAIM, p) + " can go to the payout desk; code checks the payable amount."));

        rules.add(rule("extractor: precise prompt -> exact format").andSystemSays("Reply exactly as")
                .thenAnswerWith(P13Script::extract));
        rules.add(rule("extractor: vague prompt -> prose (SIMULATION)").andSystemSays("ROLE: extractor")
                .thenAnswer("This looks like an insurance document about a claim; it mentions some amounts."));
        return rules;
    }

    private static String triage(Prompt p) {
        String facts = text(p);
        Matcher amount = AMOUNT.matcher(facts);
        boolean big = amount.find() && Integer.parseInt(amount.group(1)) > 5000;
        boolean investigated = facts.contains("UNDER_INVESTIGATION");
        return big || investigated ? "COMPLEXITY: HIGH - " + (investigated ? "under investigation" : "large amount")
                : "COMPLEXITY: LOW - routine claim";
    }

    /** TYPE from the first line (as a reader would), TOTAL from a line that says total or estimated cost. */
    private static String extract(Prompt p) {
        String doc = text(p).substring(text(p).indexOf('\n') + 1);
        String first = doc.lines().findFirst().orElse("").toUpperCase(Locale.ROOT);
        String type = first.contains("CLAIM FORM") ? "CLAIM_FORM" : first.contains("INVOICE") ? "INVOICE"
                : first.contains("PHOTOS") ? "PHOTOS" : first.contains("REPORT") ? "POLICE_REPORT"
                : first.contains("ADJUSTER NOTE") ? "ADJUSTER_NOTE" : "OTHER";
        String total = doc.lines().filter(l -> l.toLowerCase(Locale.ROOT).matches(".*(total|estimated cost).*"))
                .map(MONEY::matcher).filter(Matcher::find).map(m -> m.group(1)).reduce((a, b) -> b).orElse("none");
        return "TYPE: " + type + " | TOTAL: " + total;
    }

    private static String text(Prompt p) {
        return p.getUserMessage().getText();
    }

    private static String find(Pattern pattern, Prompt p) {
        Matcher m = pattern.matcher(text(p));
        return m.find() ? m.group(1) : "unknown";
    }

    private static String lastResult(Prompt p) {
        Message last = p.getInstructions().getLast();
        return last instanceof ToolResponseMessage r ? r.getResponses().getFirst().responseData() : "";
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"?([^,\"}]+)").matcher(json);
        return m.find() ? m.group(1) : "?";
    }

    /** How many records the n-th tool result in the prompt holds. */
    private static long count(Prompt p, int n) {
        List<String> results = p.getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                .map(m -> ((ToolResponseMessage) m).getResponses().getFirst().responseData()).toList();
        return n < results.size() ? Pattern.compile("\"claimId\"").matcher(results.get(n)).results().count() : 0;
    }
}
