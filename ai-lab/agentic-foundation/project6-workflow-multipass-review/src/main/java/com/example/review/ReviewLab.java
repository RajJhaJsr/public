package com.example.review;

import com.example.review.core.*;

import java.time.Duration;
import java.util.*;

import static com.example.review.core.Domain.*;

public final class ReviewLab {
    private final CaseDocuments repo = CaseDocuments.sample();
    private final Criteria criteria = Criteria.standard();
    private final Workflows flow;

    public ReviewLab(boolean trace) {
        flow = new Workflows(repo, () -> new SpringReviewModel(new ScriptedModel(), trace), 3, Duration.ofSeconds(10));
    }

    public ReviewLab() {
        this(false);
    }

    private static void show(Object o) {
        System.out.println(o);
    }

    private void pass(Workflows.Pass p) {
        show("Completed review tasks: " + p.completed());
        p.findings().forEach(f -> show(f.id() + " | " + f.category() + " | " + f.severity() + " | " + f.evidence() + " | " + f.issue()));
        show("Failures: " + p.failures());
        show("Synthetic business-case metrics: " + Quality.metrics(p.findings(), Quality.truth()));
    }

    private void report(Report r) {
        r.reviews().forEach(v -> show(v.route() + " | " + v.finding().id() + " | " + v.finding().severity() + " | confidence=" + v.verdict().confidence() + " | " + v.verdict().reason() + " | next step=" + v.finding().suggestedFix()));
        show("Completed=" + r.completed() + "; failures=" + r.failures() + "; complete=" + r.complete());
    }

    public void run(int stage) {
        show("\n=== Stage 6." + stage + " ===");
        switch (stage) {
            case 1 -> {
                show("Augmented model (one call with supplied context): " + flow.augmented("Assess whether the proposal fits the business case"));
                show("Workflow (host-controlled): " + flow.chain("Assess whether the proposal fits the business case"));
                var outcome = AgentComparison.run(repo);
                show("Agent (model-driven tool selection): " + outcome.status() + " model calls=" + outcome.modelCalls() + " tools=" + outcome.toolCalls() + " -> " + outcome.detail());
            }
            case 2 -> show(flow.chain("Identify the decision priorities for approving this vendor"));
            case 3 -> {
                var tasks = new ArrayList<>(flow.localPlan());
                tasks.add(flow.crossDocuments());
                pass(flow.sequential(tasks, criteria));
            }
            case 4 -> {
                for (var q : List.of("Review financial exposure", "Review strategic fit and delivery", "Review the full business case")) {
                    var c = flow.routed(q, criteria);
                    show(q + " -> " + c.enabled());
                    pass(flow.fixed(c));
                }
            }
            case 5 -> pass(flow.parallel(flow.localPlan(), criteria));
            case 6 -> {
                var a = flow.adaptive(criteria, 4);
                show("Initial: " + a.initial());
                show("Discovered: " + a.discovered());
                pass(a.result());
                show("Budget-limited: " + flow.adaptive(criteria, 1).result().failures());
            }
            case 7 -> {
                show(criteria.prompt());
                pass(flow.fixed(criteria));
            }
            case 8 -> {
                var broad = flow.fixed(Criteria.vague());
                var explicit = flow.fixed(criteria);
                var noAssumptions = flow.fixed(criteria.without(Category.ASSUMPTION));
                show("Vague: " + Quality.metrics(broad.findings(), Quality.truth()));
                show("Explicit: " + Quality.metrics(explicit.findings(), Quality.truth()));
                show("Assumption category disabled: " + Quality.metrics(noAssumptions.findings(), Quality.truth()));
                show("Synthetic fixture metrics only; disabling a category may hide material business risks in real cases.");
            }
            case 9 -> pass(flow.sequential(flow.localPlan(), criteria));
            case 10 -> pass(flow.sequential(List.of(flow.crossDocuments()), criteria));
            case 11 -> {
                var local = flow.parallel(flow.localPlan(), criteria);
                report(flow.verify(local, criteria, .90));
            }
            case 12 -> {
                var full = flow.fixed(criteria);
                pass(full);
                report(flow.verify(full, criteria, .90));
            }
            case 13 -> {
                var full = flow.fixed(Criteria.vague());
                var r = flow.verify(full, criteria, .90);
                report(r);
                show("Dismissal patterns: " + Quality.dismissalPatterns(r));
                show("Decision-brief metrics: " + Quality.metrics(r.reviews().stream().filter(v -> v.route() == ReviewRoute.REPORT).map(Review::finding).toList(), Quality.truth()));
                show("Human review: " + r.reviews().stream().filter(v -> v.route() == ReviewRoute.HUMAN_REVIEW).map(v -> v.finding().id()).toList());
            }
            default -> throw new IllegalArgumentException("Stage must be 6.1 to 6.13");
        }
    }
}
