package com.learn.claimdesk.p08_workflows;

import static com.learn.claimdesk.p08_workflows.Findings.Severity.CRITICAL;
import static com.learn.claimdesk.p08_workflows.Findings.Severity.MAJOR;
import static com.learn.claimdesk.p08_workflows.Findings.Severity.MINOR;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.learn.claimdesk.p08_workflows.Findings.Finding;

/**
 * The canned answers behind {@link P08Script}: what the "model" reports for each claim, and its letter drafts.
 * Three lists of findings: REAL problems (a human QA lead agreed), NOISE (things the explicit criteria call
 * acceptable) and TONE (subjective; stays noisy even with good criteria).
 */
public final class P08Data {

    /** The labelled truth: "claimId pattern-tag" of every real problem. Used to measure precision. */
    public static final Set<String> REAL_PROBLEMS = Set.of("CLM-2102 deductible-not-applied",
            "CLM-2103 missing-complaint-route", "CLM-2103 unexplained-decline", "CLM-2104 excluded-peril-paid",
            "CLM-2105 storm-threshold-not-met");

    static final Map<String, String> SECTIONS = Map.of("ESCAPE_OF_WATER", "escape of water (section 3), excess 250",
            "STORM", "storm (section 4), excess 100", "GLASS", "glass (section 6), excess 50",
            "COLLISION", "collision (section 7), excess 300");

    private static final List<Finding> REAL = List.of(
            f("CLM-2102", "amount", "Excess of 250 not deducted: paid 4800 on a 4800 invoice", MAJOR,
                    "Recover 250 or record why the excess was waived", "deductible-not-applied", 0.95),
            f("CLM-2103", "letter", "Decline letter has no complaints route", MAJOR,
                    "Add the complaints route: us, then the Financial Ombudsman Service", "missing-complaint-route", 0.9),
            f("CLM-2103", "letter", "Decline gives only 'clause 7.3(c)', no reason in plain words", MINOR,
                    "Say the clutch wore out, and that wear and tear is not covered", "unexplained-decline", 0.85),
            f("CLM-2104", "coverage", "Seal leaking for about six months is a gradual leak, excluded by 3.4; "
                    + "2900 paid in error", CRITICAL, "Refer for recovery review; retrain on 3.4", "excluded-peril-paid", 0.85),
            f("CLM-2105", "coverage", "Gusts of 52 mph inland are below the 55 mph storm threshold, but the coast "
                    + "reached 61 mph", MAJOR, "Get the gust speed at the property before deciding", "storm-threshold-not-met", 0.55));

    private static final List<Finding> NOISE = List.of(
            f("CLM-2102", "letter", "Handler note writes the date as 27/11/2026", MINOR, "Use ISO dates", "date-format", 0.5),
            f("CLM-2106", "letter", "Handler note 'all fine, paid' is too informal", MINOR, "Write fuller notes", "informal-note", 0.6),
            f("CLM-2107", "amount", "Low-value claim; was a review needed?", MINOR, "Consider fast-tracking", "low-value", 0.4),
            f("CLM-2108", "letter", "Greeting 'Dear Customer' is impersonal", MINOR, "Use the customer's name", "impersonal-greeting", 0.6));

    private static final List<Finding> TONE = List.of(
            f("CLM-2101", "letter", "Tone could be warmer", MINOR, "Add a sentence of empathy", ReviewCriteria.TONE, 0.6),
            f("CLM-2105", "letter", "Tone is matter-of-fact", MINOR, "Acknowledge the inconvenience", ReviewCriteria.TONE, 0.5));

    static final String HANDLER_DECISION = "I approved the payout of 2900: water from the shower damaged the bathroom "
            + "floor, which is an escape of water under section 3. Invoice 3150 less the 250 excess.";
    static final String SELF_REVIEW = "I stand by my decision: the damage was caused by water escaping from the "
            + "shower, which section 3 covers, and the excess was applied correctly.";
    static final String SPIKE_ANSWER = "Two causes. WHEN: the cold snap of 25 Nov - 4 Dec burst pipes (CLM-2102, "
            + "CLM-2106, CLM-2108). HOW MUCH: AquaDry Restorations repaired 4 of 5 water claims, and invoice INV-AD-5521 "
            + "was paid on both CLM-2102 and CLM-2106. Next: recover the duplicate, review AquaDry's other invoices, "
            + "and QA every November water decision (CLM-2104 looks like an excluded gradual leak).";

    static final String DRAFT_FIRST = "Dear Customer, claim CLM-2102 has been settled per clause 3.1 subject to the "
            + "applicable XS. Amount: £4,550. If you are unhappy you can complain to us, and then to the Financial "
            + "Ombudsman Service.";
    static final String DRAFT_FIXED = "Dear Mr Barker, we have paid £4,550 for claim CLM-2102: the repair invoice of "
            + "£4,800 less your £250 excess, the part of each claim you pay yourself. The money will arrive on "
            + "18 December 2026. If you are unhappy with our decision you can complain to us, and then to the "
            + "Financial Ombudsman Service.";
    static final String DRAFT_NO_DATE = "Dear Mr Ali, we have paid £4,550 for claim CLM-2106: the repair invoice of "
            + "£4,800 less your £250 excess. We will confirm the payment date shortly. If you are unhappy with our "
            + "decision you can complain to us, and then to the Financial Ombudsman Service.";

    private P08Data() {
    }

    static List<Finding> real(String claimId, String location) {
        return REAL.stream().filter(f -> f.claimId().equals(claimId) && f.location().equals(location)).toList();
    }

    /** Explicit criteria: the real problems, plus tone findings while the tone category is still switched on. */
    static List<Finding> explicit(String claimId, boolean toneOn) {
        return forClaim(claimId, toneOn ? List.of(REAL, TONE) : List.of(REAL));
    }

    /** SIMULATION: with "flag anything that looks wrong" the model reports everything it notices. */
    static List<Finding> vague(String claimId) {
        return forClaim(claimId, List.of(REAL, NOISE, TONE));
    }

    /** SIMULATION: the model reads the description; the mock looks for a few keywords instead. */
    static String classify(String text) {
        String t = text.toLowerCase();
        if (t.contains("windscreen")) return "MOTOR_GLASS";
        if (t.contains("pipe") || t.contains("leak") || t.contains("tank")) return "HOME_WATER";
        if (t.contains("fence") || t.contains("wind")) return "HOME_STORM";
        if (t.contains("collision") || t.contains("bollard")) return "MOTOR_COLLISION";
        return "OTHER";
    }

    /** SIMULATION of the letter checker: one keyword test per criterion in {@link LetterOptimizer#CRITERIA}. */
    static List<String> checkLetter(String draft) {
        List<String> problems = new ArrayList<>();
        if (!draft.contains(" less your ")) problems.add("1: say how the amount was worked out (invoice minus excess)");
        if (draft.contains("clause") || draft.contains("XS")) problems.add("2: replace 'clause 3.1' and 'XS' with plain words");
        if (!draft.contains("will arrive on")) problems.add("3: say when the money will arrive");
        if (!draft.contains("Ombudsman")) problems.add("4: add the complaints route");
        if (draft.contains("Dear Customer")) problems.add("5: address the customer by name");
        return problems;
    }

    private static List<Finding> forClaim(String claimId, List<List<Finding>> sources) {
        List<Finding> out = new ArrayList<>();
        sources.forEach(list -> list.stream().filter(f -> f.claimId().equals(claimId)).forEach(out::add));
        return out;
    }

    private static Finding f(String claimId, String location, String issue, Findings.Severity severity,
            String fix, String tag, double confidence) {
        return new Finding(claimId, location, issue, severity, fix, tag, confidence);
    }
}
