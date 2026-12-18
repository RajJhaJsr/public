package com.example.review;

import com.example.review.core.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.example.review.core.Domain.*;

public final class CoreChecks {
    private static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
        System.out.println("PASS " + message);
    }

    static Set<String> ids(Collection<Finding> findings) {
        var result = new HashSet<String>();
        findings.forEach(f -> result.add(f.id()));
        return result;
    }

    public static void main(String[] args) { run(); }

    public static void run() {
        checks = 0;
        var repo = CaseDocuments.sample();
        var criteria = Criteria.standard();
        var calls = new AtomicInteger();
        var flow = new Workflows(repo, () -> { calls.incrementAndGet(); return new ScriptedModel(); }, 3, Duration.ofSeconds(2));

        check(repo.files().size() == 3, "three procurement documents");
        check(repo.valid(repo.file("BusinessCase.md").evidence("First-year approved budget ceiling: $180,000.")), "exact document evidence accepted");
        check(!repo.valid(new Evidence("BusinessCase.md", 1, "fabricated")), "fabricated evidence rejected");
        check(!repo.valid(new Evidence("../secret", 1, "anything")), "unknown document rejected");
        check(flow.augmented("assess proposal").contains("Procurement case summary"), "augmented model");
        int before = calls.get();
        flow.chain("assess proposal");
        check(calls.get() - before == 2, "chain uses two model calls");

        check(flow.routed("financial exposure", criteria).enabled().equals(Set.of(Category.FINANCIAL)), "financial route");
        check(!flow.routed("strategic fit", criteria).enabled().contains(Category.FINANCIAL), "strategic route excludes financial category");
        check(flow.routed("everything", criteria).enabled().equals(criteria.enabled()), "full route");
        check(flow.routed("financial", criteria.without(Category.FINANCIAL)).enabled().isEmpty(), "route cannot bypass host policy");

        var local = flow.parallel(flow.localPlan(), criteria);
        check(local.failures().isEmpty(), "parallel review completes");
        check(local.completed().size() == 3, "each document reviewed once");
        check(ids(local.findings()).equals(Set.of("F-OWNER", "F-QUOTE", "F-NET")), "local findings stay document-scoped");
        check(!ids(local.findings()).contains("F-RENEWAL"), "local passes do not claim cross-document discrepancy");

        var cross = flow.sequential(List.of(flow.crossDocuments()), criteria);
        check(ids(cross.findings()).equals(Set.of("F-RENEWAL", "F-OUTCOME", "F-BUDGET")), "cross-document review detects budget, renewal and outcome mismatches");
        check(cross.findings().getFirst().related().size() == 2, "cross-document evidence retained");

        var full = flow.fixed(criteria);
        check(full.completed().size() == 4, "fixed plan completes local and cross-document passes");
        check(ids(full.findings()).size() == 6, "six candidates in the business case");
        check(full.findings().stream().allMatch(f -> Criteria.valid(f, repo)), "candidate evidence and shapes are valid");

        var adaptive = flow.adaptive(criteria, 4);
        check(adaptive.initial().size() == 1, "adaptive review starts at the business case");
        check(adaptive.discovered().size() == 3, "adaptive review discovers proposal, finance and reconciliation tasks");
        check(adaptive.result().failures().isEmpty(), "adaptive plan completes within budget");
        check(ids(adaptive.result().findings()).equals(ids(full.findings())), "adaptive and fixed plans cover the same fixture issues");
        check(!flow.adaptive(criteria, 1).result().failures().isEmpty(), "adaptive budget records a coverage gap");

        var broad = flow.fixed(Criteria.vague());
        check(ids(broad.findings()).contains("F-PRESENTATION"), "vague criteria adds presentation noise");
        check(!ids(full.findings()).contains("F-PRESENTATION"), "explicit criteria excludes presentation preferences");
        check(!ids(flow.fixed(criteria.without(Category.ASSUMPTION)).findings()).contains("F-OWNER"), "temporarily disable assumption category");
        check(Quality.metrics(broad.findings(), Quality.truth()).precision() == 5.0 / 7, "baseline fixture precision");
        check(Quality.metrics(full.findings(), Quality.truth()).precision() == 5.0 / 6, "explicit fixture precision");

        before = calls.get();
        var report = flow.verify(full, criteria, .90);
        check(calls.get() - before == 6, "fresh verifier for each distinct candidate");
        check(report.complete(), "complete decision review");
        check(report.reviews().stream().filter(r -> r.route() == ReviewRoute.REPORT).count() == 4, "four findings ready for the decision brief");
        check(report.reviews().stream().anyMatch(r -> r.finding().id().equals("F-RENEWAL") && r.route() == ReviewRoute.HUMAN_REVIEW), "uncertain renewal risk routes to human");
        check(report.reviews().stream().anyMatch(r -> r.finding().id().equals("F-OWNER") && r.route() == ReviewRoute.DISMISSED), "independent verifier rejects unsupported missing-owner claim");
        check(Quality.dismissalPatterns(report).get("MISSING_OWNER") == 1, "dismissal pattern tracked");

        var combined = flow.verify(Workflows.merge(full, full), criteria, .9);
        check(combined.reviews().size() == 6, "duplicate findings consolidated");
        check(flow.verify(broad, criteria, .9).reviews().stream().anyMatch(r -> r.finding().id().equals("F-PRESENTATION") && r.route() == ReviewRoute.DISMISSED), "host policy dismisses disabled category");

        var finding = full.findings().getFirst();
        var bad = new Finding(finding.id(), finding.category(), finding.severity(), new Evidence(finding.evidence().file(), 999, "fake"), finding.related(), finding.issue(), finding.impact(), finding.suggestedFix(), finding.detectedPattern(), finding.confidence());
        check(!flow.verify(new Workflows.Pass(List.of(bad), List.of(), List.of()), criteria, .9).complete(), "invalid evidence cannot be silently ignored");

        var failing = new Workflows(repo, () -> new ScriptedModel() {
            @Override public Findings local(BusinessDocument doc, Criteria c) {
                if (doc.name().equals("FinanceModel.md")) throw new IllegalStateException("offline");
                return super.local(doc, c);
            }
        }, 2, Duration.ofSeconds(2));
        var partial = failing.fixed(criteria);
        check(partial.failures().size() == 1, "failed document task retained as coverage gap");
        check(partial.completed().size() == 3, "other review work survives worker failure");
        check(!failing.verify(partial, criteria, .9).complete(), "partial decision review is not marked complete");

        var slow = new Workflows(repo, () -> new ScriptedModel() {
            @Override public Findings local(BusinessDocument doc, Criteria c) {
                try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return super.local(doc, c);
            }
        }, 1, Duration.ofMillis(30));
        check(slow.parallel(slow.localPlan(), criteria).failures().stream().allMatch(x -> x.reason().equals("TIMEOUT")), "bounded parallel timeout");

        var failVerify = new Workflows(repo, () -> new ScriptedModel() {
            @Override public Verdict verify(Finding f, List<BusinessDocument> docs, Criteria c) { throw new IllegalStateException("offline"); }
        }, 1, Duration.ofSeconds(2));
        var failed = failVerify.verify(full, criteria, .9);
        check(!failed.complete(), "verifier error preserved");
        check(failed.reviews().stream().allMatch(r -> r.route() == ReviewRoute.HUMAN_REVIEW), "failed verification routes to human review");
        check(!Criteria.score(Double.NaN) && !Criteria.score(1.1) && Criteria.score(.5), "confidence range validated");
        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
