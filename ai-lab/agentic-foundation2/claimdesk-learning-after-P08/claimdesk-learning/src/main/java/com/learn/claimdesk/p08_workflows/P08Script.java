package com.learn.claimdesk.p08_workflows;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.p08_workflows.Findings.Finding;
import com.learn.claimdesk.p08_workflows.Findings.LetterCheck;
import com.learn.claimdesk.p08_workflows.Findings.Plan;
import com.learn.claimdesk.p08_workflows.Findings.StepResult;

import tools.jackson.databind.json.JsonMapper;

/**
 * The scripted "brain" for P8. Every system prompt starts with "ROLE: ...", so each rule knows which workflow
 * step is calling. Reviews are table-driven ({@link P08Data}): one rule per role covers all eight claims.
 * SIMULATION spots, each a visible rule:
 * <ul>
 * <li>Vague criteria: the reviewer also reports the "noise" findings. "Be conservative" only drops its own
 * least confident findings, a real one included.</li>
 * <li>Tone stays noisy even with explicit criteria, until the category is switched off.</li>
 * <li>Voting: answers on the borderline claim spread like sampled answers do (a fixed sequence).</li>
 * <li>Self-review: with its own decision in the history, the reviewer agrees with itself.</li>
 * <li>Classifier and letter checker: keyword checks standing in for the model's reading.</li>
 * </ul>
 */
public final class P08Script {

    public static final String NAME = "P08Script";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern CLAIM_ID = Pattern.compile("CLM-\\d{4}");
    private static final Pattern EXCESS_FROM_COVERAGE = Pattern.compile("coverage: [^\\n]*excess (\\d+)");

    private P08Script() {
    }

    public static List<MockRule> rules() {
        // SIMULATION of sampling spread on a borderline case: 5 calls -> 3 NOT_COVERED, 2 COVERED, in any order.
        AtomicInteger votes = new AtomicInteger();
        List<String> spread = List.of("NOT_COVERED", "COVERED", "NOT_COVERED", "COVERED", "NOT_COVERED");
        return List.of(
                // ---- stage 1: fixed chain, one rule per step
                rule("chain: coverage").andSystemSays("ROLE: coverage-reviewer").thenAnswerWith(p -> json(
                        new StepResult(P08Data.real(claim(p), "coverage"), P08Data.SECTIONS.get(peril(p))))),
                rule("chain: amount, excess known").andSystemSays("ROLE: amount-reviewer")
                        .andPromptMatches("coverage step named the excess", p -> excess(p) != null)
                        .thenAnswerWith(p -> json(new StepResult(P08Data.real(claim(p), "amount"),
                                "payout checked against invoice minus excess " + excess(p)))),
                rule("chain: amount, excess unknown").andSystemSays("ROLE: amount-reviewer").thenAnswerWith(p -> json(
                        new StepResult(List.of(), "cannot check the payout: no earlier step named the excess"))),
                rule("chain: letter").andSystemSays("ROLE: letter-reviewer").thenAnswerWith(p -> json(
                        new StepResult(P08Data.real(claim(p), "letter"), "letter checked"))),

                // ---- stage 1: dynamic plan, most progressed situation first
                rule("plan: answer").andSystemSays("ROLE: planner").whenUserSays("duplicate_invoices ->")
                        .thenAnswer(json(new Plan(List.of(), "Both causes found.", P08Data.SPIKE_ANSWER))),
                rule("plan: adapt to shop share").andSystemSays("ROLE: planner").whenUserSays("AquaDry Restorations=4")
                        .thenAnswer(json(new Plan(List.of("duplicate_invoices"), "One firm repaired 4 of 5 water claims: "
                                + "NEW step, check its invoices before anything else.", null))),
                rule("plan: after weather").andSystemSays("ROLE: planner").whenUserSays("weather_events ->")
                        .thenAnswer(json(new Plan(List.of("repair_shop_share"), "The cold snap explains WHEN, not "
                                + "why the amounts are so high. Check who did the repairs.", null))),
                rule("plan: after payouts").andSystemSays("ROLE: planner").whenUserSays("payouts_by_month ->")
                        .thenAnswer(json(new Plan(List.of("weather_events", "repair_shop_share"),
                                "Spike confirmed in November. Weather is the most likely cause; check it first.", null))),
                rule("plan: first map").andSystemSays("ROLE: planner")
                        .thenAnswer(json(new Plan(List.of("payouts_by_month", "weather_events"),
                                "First confirm the spike and when it happened.", null))),

                // ---- stage 2: routing and voting
                rule("classify (SIMULATION: keywords)").andSystemSays("ROLE: classifier")
                        .thenAnswerWith(p -> P08Data.classify(p.getUserMessage().getText())),
                rule("vote: borderline (SIMULATION: spread)").andSystemSays("ROLE: coverage-voter")
                        .andPromptMatches("claim is CLM-2105", p -> "CLM-2105".equals(claim(p)))
                        .thenAnswerWith(p -> spread.get(votes.getAndIncrement() % spread.size())),
                rule("vote: clear case").andSystemSays("ROLE: coverage-voter").thenAnswer("COVERED"),

                // ---- stage 3 + 4: one QA review call per claim; the criteria decide what comes back
                rule("review: explicit criteria").andSystemSays("ROLE: qa-reviewer").andSystemSays("SEVERITY LEVELS")
                        .thenAnswerWith(p -> review(P08Data.explicit(claim(p), sys(p).contains("- tone:")))),
                rule("review: conservative (SIMULATION)").andSystemSays("ROLE: qa-reviewer").andSystemSays("Be conservative")
                        .thenAnswerWith(p -> review(P08Data.vague(claim(p)).stream().filter(f -> f.confidence() >= 0.6).toList())),
                rule("review: vague (SIMULATION)").andSystemSays("ROLE: qa-reviewer")
                        .thenAnswerWith(p -> review(P08Data.vague(claim(p)))),
                rule("handler decides").andSystemSays("ROLE: claims-handler").whenUserSays("Decide claim CLM-2104")
                        .thenAnswer(P08Data.HANDLER_DECISION),
                rule("self-review defends (SIMULATION)").andSystemSays("ROLE: claims-handler")
                        .whenUserSays("review your decision").andHistoryMentions("I approved")
                        .thenAnswer(json(new StepResult(List.of(), P08Data.SELF_REVIEW))),
                rule("cross-claim").andSystemSays("ROLE: cross-claim-reviewer").thenAnswerWith(P08Script::crossClaim),

                // ---- stage 5: evaluator-optimizer
                rule("writer: no payment date").andSystemSays("ROLE: letter-writer").whenUserSays("Payment date: unknown")
                        .thenAnswer(P08Data.DRAFT_NO_DATE),
                rule("writer: rewrite with feedback").andSystemSays("ROLE: letter-writer").whenUserSays("Reviewer feedback")
                        .thenAnswer(P08Data.DRAFT_FIXED),
                rule("writer: first draft").andSystemSays("ROLE: letter-writer").thenAnswer(P08Data.DRAFT_FIRST),
                rule("checker (SIMULATION: keywords)").andSystemSays("ROLE: letter-checker").thenAnswerWith(p -> {
                    String text = p.getUserMessage().getText();
                    List<String> problems = P08Data.checkLetter(text.substring(text.indexOf("<<<"), text.indexOf(">>>")));
                    return json(new LetterCheck(problems.isEmpty(), problems));
                }));
    }

    /**
     * The cross-claim reviewer reads the table it was sent. The mock spots an invoice that appears on two rows,
     * so it can only find what is in the prompt: exactly why the cross-claim pass needs all claims in one view.
     */
    private static String crossClaim(Prompt prompt) {
        Map<String, List<String>> claimsByInvoice = new TreeMap<>();
        for (String row : prompt.getUserMessage().getText().split("\n")) {
            String[] cells = row.split(" \\| ");
            if (cells.length == 7 && cells[0].startsWith("CLM-")) {
                claimsByInvoice.computeIfAbsent(cells[4] + " (" + cells[3] + ")", k -> new ArrayList<>()).add(cells[0]);
            }
        }
        List<Finding> findings = new ArrayList<>();
        claimsByInvoice.forEach((invoice, claims) -> {
            if (claims.size() > 1) {
                findings.add(new Finding(String.join(", ", claims), "cross-claim", "Invoice " + invoice
                        + " was paid on " + claims.size() + " claims", Findings.Severity.CRITICAL,
                        "Hold further payments to this firm; recover the duplicate; refer to the fraud team",
                        "duplicate-invoice", 0.9));
            }
        });
        return json(new StepResult(findings, findings.isEmpty() ? "no cross-claim pattern" : "duplicate invoice found"));
    }

    private static String review(List<Finding> findings) {
        return json(new StepResult(findings, findings.size() + " finding(s)"));
    }

    static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    private static String sys(Prompt prompt) {
        return prompt.getSystemMessage().getText();
    }

    /** The first claim id in the newest user message: the case file always starts with it. */
    private static String claim(Prompt prompt) {
        Matcher m = CLAIM_ID.matcher(prompt.getUserMessage().getText());
        return m.find() ? m.group() : "?";
    }

    private static String peril(Prompt prompt) {
        Matcher m = Pattern.compile("(HOME|MOTOR) / (\\w+)").matcher(prompt.getUserMessage().getText());
        return m.find() ? m.group(2) : "?";
    }

    private static String excess(Prompt prompt) {
        Matcher m = EXCESS_FROM_COVERAGE.matcher(prompt.getUserMessage().getText());
        return m.find() ? m.group(1) : null;
    }
}
