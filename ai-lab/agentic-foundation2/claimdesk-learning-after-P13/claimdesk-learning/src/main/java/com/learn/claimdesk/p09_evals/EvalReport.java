package com.learn.claimdesk.p09_evals;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import com.learn.claimdesk.p09_evals.Evals.CaseResult;
import com.learn.claimdesk.p09_evals.Evals.ReviewerVerdict;

/**
 * Console tables. A good eval report answers three questions at a glance: which cases fail and WHY, how each
 * segment does (an overall score hides weak segments), and, when comparing versions, what got fixed and what broke.
 */
public final class EvalReport {

    /** v1 vs v2: the cases each change fixed or broke, and whether to ship. */
    public record Comparison(int basePassed, int candidatePassed, List<String> fixed, List<String> broken, String verdict) {
    }

    private EvalReport() {
    }

    public static void printCases(List<CaseResult> results) {
        for (CaseResult r : results) {
            System.out.printf("  %-4s %-11s %-4s %s%n", r.run().evalCase().id(), r.run().evalCase().segment(),
                    r.passed() ? "PASS" : "FAIL", r.passed() ? "" : String.join(" | ", r.failedGraders()));
        }
        System.out.printf("  passed %d of %d%n", passed(results), results.size());
    }

    /** Pass rate per segment, e.g. "escalation 3/4". */
    public static Map<String, int[]> bySegment(List<CaseResult> results) {
        Map<String, int[]> segments = new TreeMap<>(); // segment -> {passed, total}
        for (CaseResult r : results) {
            int[] counts = segments.computeIfAbsent(r.run().evalCase().segment(), k -> new int[2]);
            counts[0] += r.passed() ? 1 : 0;
            counts[1]++;
        }
        return segments;
    }

    /**
     * Same dataset, two prompt versions. Ship only with NO broken cases: a change that fixes one case and breaks
     * another has the same score, but it is a different product, and the broken case may matter more.
     */
    public static Comparison compare(List<CaseResult> base, List<CaseResult> candidate) {
        String a = base.get(0).run().promptVersion();
        String b = candidate.get(0).run().promptVersion();
        List<String> fixed = new ArrayList<>();
        List<String> broken = new ArrayList<>();
        System.out.printf("  %-4s %-11s %-5s %-5s %s%n", "case", "segment", a, b, "change");
        for (int i = 0; i < base.size(); i++) {
            CaseResult x = base.get(i);
            CaseResult y = candidate.get(i);
            String id = x.run().evalCase().id();
            String change = x.passed() == y.passed() ? "" : (y.passed() ? "FIXED" : "BROKEN: " + String.join(" | ", y.failedGraders()));
            if (y.passed() && !x.passed()) {
                fixed.add(id);
            }
            if (x.passed() && !y.passed()) {
                broken.add(id);
            }
            System.out.printf("  %-4s %-11s %-5s %-5s %s%n", id, x.run().evalCase().segment(), mark(x), mark(y), change);
        }
        Map<String, int[]> segA = bySegment(base);
        Map<String, int[]> segB = bySegment(candidate);
        System.out.println("  by segment:");
        segA.forEach((segment, n) -> System.out.printf("    %-11s %s %d/%d   %s %d/%d%n", segment, a, n[0], n[1], b,
                segB.get(segment)[0], segB.get(segment)[1]));
        System.out.printf(Locale.ROOT, "  avg input tokens per case: %s %.0f   %s %.0f%n", a, avgTokens(base), b, avgTokens(candidate));
        System.out.printf(Locale.ROOT, "  cost for the whole dataset: %s $%.5f   %s $%.5f%n", a, cost(base), b, cost(candidate));
        String verdict = broken.isEmpty() ? "SHIP " + b + ": nothing broke" : "DO NOT SHIP " + b + ": it breaks " + broken
                + " (fixes " + fixed + ")";
        System.out.println("  " + verdict);
        return new Comparison(passed(base), passed(candidate), fixed, broken, verdict);
    }

    /**
     * Reviewer feedback loop: how often people DISMISS each pattern tag. A tag that is mostly dismissed is a rule that
     * raises false alarms; fix or switch it off (P8). Small counts prove little, so they are only marked "watch".
     */
    public static List<String> noisyTags(List<ReviewerVerdict> verdicts, double maxDismissRate, int minCount) {
        Map<String, int[]> perTag = new TreeMap<>(); // tag -> {dismissed, total}
        for (ReviewerVerdict v : verdicts) {
            int[] n = perTag.computeIfAbsent(v.patternTag(), k -> new int[2]);
            n[0] += v.verdict().equals("DISMISSED") ? 1 : 0;
            n[1]++;
        }
        List<String> noisy = new ArrayList<>();
        perTag.forEach((tag, n) -> {
            double rate = (double) n[0] / n[1];
            String flag = rate > maxDismissRate ? (n[1] >= minCount ? "  <- NOISY: fix or switch off" : "  <- watch (too few)") : "";
            System.out.printf(Locale.ROOT, "  %-26s dismissed %d of %d (%3.0f%%)%s%n", tag, n[0], n[1], 100 * rate, flag);
            if (rate > maxDismissRate && n[1] >= minCount) {
                noisy.add(tag);
            }
        });
        return noisy;
    }

    private static String mark(CaseResult r) {
        return r.passed() ? "PASS" : "FAIL";
    }

    private static int passed(List<CaseResult> results) {
        return (int) results.stream().filter(CaseResult::passed).count();
    }

    private static double avgTokens(List<CaseResult> results) {
        return results.stream().mapToLong(r -> r.run().inputTokens()).average().orElse(0);
    }

    private static double cost(List<CaseResult> results) {
        return results.stream().mapToDouble(r -> r.run().cost()).sum();
    }
}
