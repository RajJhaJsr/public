package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.Domain.ClosedDecision;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.p08_workflows.DynamicPlanner;
import com.learn.claimdesk.p08_workflows.DynamicPlanner.Investigation;
import com.learn.claimdesk.p08_workflows.DynamicPlanner.Round;
import com.learn.claimdesk.p08_workflows.Findings.Finding;
import com.learn.claimdesk.p08_workflows.Findings.Severity;
import com.learn.claimdesk.p08_workflows.Findings.StepResult;
import com.learn.claimdesk.p08_workflows.LetterOptimizer;
import com.learn.claimdesk.p08_workflows.LetterOptimizer.LetterFacts;
import com.learn.claimdesk.p08_workflows.LetterOptimizer.Result;
import com.learn.claimdesk.p08_workflows.LetterOptimizer.Status;
import com.learn.claimdesk.p08_workflows.P08Data;
import com.learn.claimdesk.p08_workflows.P08Script;
import com.learn.claimdesk.p08_workflows.ParallelRunner;
import com.learn.claimdesk.p08_workflows.ParallelRunner.Vote;
import com.learn.claimdesk.p08_workflows.QaReviewer;
import com.learn.claimdesk.p08_workflows.QaReviewer.MultiPass;
import com.learn.claimdesk.p08_workflows.ReviewChain;
import com.learn.claimdesk.p08_workflows.ReviewChain.ChainResult;
import com.learn.claimdesk.p08_workflows.ReviewCriteria;
import com.learn.claimdesk.p08_workflows.ReviewCriteria.Split;
import com.learn.claimdesk.p08_workflows.Router;
import com.learn.claimdesk.p08_workflows.Router.Route;
import com.learn.claimdesk.p08_workflows.Router.Routed;

/**
 * P8 - Workflow patterns and review pipelines. Run alone: mvn test -Dtest=P08*
 * Good breakpoints: ReviewChain.review (notes passed forward), DynamicPlanner.investigate (the plan each round),
 * ParallelRunner.sections, QaReviewer.selfReview (the history the reviewer sees), LetterOptimizer.write.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P08WorkflowsTest {

    private static final List<ClosedDecision> DECISIONS = Fixtures.closedDecisions();
    private static final Set<String> TONE_OFF = Set.of(ReviewCriteria.TONE);

    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P08Script.NAME, P08Script.rules(), tracer);
    // For runs over all 8 claims: counts calls and cost, prints a table instead of 30+ trace blocks.
    private final AgentTracer quietTracer = new AgentTracer(false);
    private final MockChatModel quiet = new MockChatModel(P08Script.NAME, P08Script.rules(), quietTracer);

    @Test
    void stage1_fixedChain_vs_adaptivePlan() {
        banner("STAGE 1a - prompt chain on CLM-2102: coverage -> amount -> letter, each note feeds the next step");
        ChainResult chain = new ReviewChain(model).review(decision("QA-02"));
        chain.notes().forEach(note -> System.out.println("  note  " + note));
        chain.findings().forEach(P08WorkflowsTest::print);
        assertThat(chain.notes().get(0)).contains("excess 250");
        assertThat(tags(chain.findings())).containsExactly("deductible-not-applied");
        assertThat(tracer.calls()).hasSize(3); // one focused call per step, always the same three

        banner("STAGE 1b - dynamic decomposition: 'Why did water-damage payouts spike?'");
        Investigation inv = new DynamicPlanner(model).investigate("Why did water-damage payouts spike in November?");
        List<String> stepsRun = new ArrayList<>();
        for (Round r : inv.rounds()) {
            System.out.println("  round " + r.number() + " plan " + r.plan().nextSteps() + " - " + r.plan().reasoning());
            if (r.stepRun() != null) {
                System.out.println("          ran " + r.stepRun() + " -> " + r.stepResult());
                stepsRun.add(r.stepRun());
            }
        }
        System.out.println("  ANSWER: " + inv.answer());
        assertThat(inv.rounds().get(0).plan().nextSteps()).doesNotContain("duplicate_invoices"); // not in the first plan
        assertThat(stepsRun).containsExactly("payouts_by_month", "weather_events", "repair_shop_share", "duplicate_invoices");
        assertThat(inv.answer()).contains("cold snap", "INV-AD-5521");
    }

    @Test
    void stage2_routing_sectioning_voting() {
        banner("STAGE 2a - routing: a cheap classifier call, then a specialised prompt on the right model tier");
        Router router = new Router(model);
        List<String> rows = new ArrayList<>();
        for (String id : List.of("QA-07", "QA-02", "QA-03")) {
            int before = tracer.calls().size();
            Routed routed = router.review(decision(id));
            double cost = tracer.calls().subList(before, tracer.calls().size()).stream().mapToDouble(AgentTracer.Call::cost).sum();
            rows.add(String.format(Locale.ROOT, "  %s  %-16s %-12s findings=%s  cost=$%.6f", routed.claimId(),
                    routed.route(), routed.model(), tags(routed.findings()), cost));
            assertThat(routed.route()).isEqualTo(Router.routeInCode(decision(id))); // the peril field agrees
        }
        rows.forEach(System.out::println);
        assertThat(rows.get(0)).contains("MOTOR_GLASS", "mock-haiku");
        assertThat(rows.get(1)).contains("HOME_WATER", "mock-sonnet", "deductible-not-applied");

        banner("STAGE 2b - sectioning: coverage, amount and letter of CLM-2102 at the same time");
        ReviewChain steps = new ReviewChain(model);
        List<Callable<StepResult>> sections = new ArrayList<>();
        for (String step : ReviewChain.STEPS) {
            sections.add(() -> {
                System.out.println("  [" + step + "] running on a virtual thread: " + Thread.currentThread().isVirtual());
                return steps.runStep(step, decision("QA-02"), List.of()); // no earlier notes: that is the point
            });
        }
        List<StepResult> results = ParallelRunner.sections(sections);
        for (int i = 0; i < results.size(); i++) {
            System.out.println("  " + ReviewChain.STEPS.get(i) + ": " + results.get(i).carryForward()
                    + " " + tags(results.get(i).findings()));
        }
        assertThat(results.get(1).carryForward()).contains("cannot check the payout");
        assertThat(results.stream().flatMap(r -> r.findings().stream()).toList()).isEmpty(); // the chain found one

        banner("STAGE 2c - voting: the same coverage question 5 times (SIMULATION of sampling spread)");
        QaReviewer reviewer = new QaReviewer(quiet);
        Vote borderline = ParallelRunner.vote(() -> reviewer.coverageVerdict(decision("QA-05")), 5);
        Vote clear = ParallelRunner.vote(() -> reviewer.coverageVerdict(decision("QA-07")), 5);
        System.out.println("  CLM-2105 storm fence: " + borderline + (borderline.agreement() < 0.8 ? "  -> a person decides" : ""));
        System.out.println("  CLM-2107 windscreen:  " + clear);
        assertThat(borderline.winner()).isEqualTo("NOT_COVERED");
        assertThat(borderline.agreement()).isEqualTo(0.6);
        assertThat(clear.agreement()).isEqualTo(1.0);
    }

    @Test
    void stage3_vagueVsExplicitCriteria_noisyCategoryOff_confidenceRouting() {
        QaReviewer reviewer = new QaReviewer(quiet);
        Map<String, String> criteria = new LinkedHashMap<>();
        criteria.put("vague", ReviewCriteria.VAGUE);
        criteria.put("vague + 'be conservative'", ReviewCriteria.CONSERVATIVE);
        criteria.put("explicit, tone on", ReviewCriteria.explicit(Set.of()));
        criteria.put("explicit, tone off", ReviewCriteria.explicit(TONE_OFF));

        banner("STAGE 3a - the same 8 decisions under four sets of criteria (labelled truth: 5 real problems)");
        System.out.printf("  %-26s %8s %5s %10s %7s%n", "criteria", "findings", "real", "precision", "recall");
        Map<String, List<Finding>> byCriteria = new LinkedHashMap<>();
        for (Map.Entry<String, String> c : criteria.entrySet()) {
            List<Finding> all = new ArrayList<>();
            DECISIONS.forEach(d -> all.addAll(reviewer.review(d, c.getValue()).findings()));
            byCriteria.put(c.getKey(), all);
            long real = all.stream().filter(P08WorkflowsTest::isReal).count();
            System.out.printf(Locale.ROOT, "  %-26s %8d %5d %9.0f%% %6.0f%%%n", c.getKey(), all.size(), real,
                    100 * ReviewCriteria.precision(all, P08Data.REAL_PROBLEMS), 100.0 * real / P08Data.REAL_PROBLEMS.size());
        }
        assertThat(ReviewCriteria.precision(byCriteria.get("vague"), P08Data.REAL_PROBLEMS)).isEqualTo(5.0 / 11);
        assertThat(ReviewCriteria.precision(byCriteria.get("vague + 'be conservative'"), P08Data.REAL_PROBLEMS)).isEqualTo(4.0 / 7);
        assertThat(tags(byCriteria.get("vague + 'be conservative'"))).doesNotContain("storm-threshold-not-met"); // lost a real one
        assertThat(ReviewCriteria.precision(byCriteria.get("explicit, tone off"), P08Data.REAL_PROBLEMS)).isEqualTo(1.0);

        banner("STAGE 3b - findings per pattern tag under explicit criteria: which category is noisy?");
        Map<String, int[]> perTag = new TreeMap<>(); // tag -> {reported, real}
        for (Finding f : byCriteria.get("explicit, tone on")) {
            int[] counts = perTag.computeIfAbsent(f.patternTag(), t -> new int[2]);
            counts[0]++;
            counts[1] += isReal(f) ? 1 : 0;
        }
        perTag.forEach((tag, n) -> System.out.printf("  %-26s reported=%d real=%d%s%n", tag, n[0], n[1], n[1] == 0 ? "  <- noisy" : ""));
        assertThat(perTag.get(ReviewCriteria.TONE)[1]).isZero();
        assertThat(ReviewCriteria.withoutDisabled(byCriteria.get("explicit, tone on"), TONE_OFF)).hasSize(5);
        assertThat(ReviewCriteria.explicit(TONE_OFF)).doesNotContain("- tone:"); // out of the prompt too

        banner("STAGE 3c - one finding format; confidence below 0.7 goes to a person");
        Split split = ReviewCriteria.routeByConfidence(byCriteria.get("explicit, tone off"), 0.7);
        System.out.println("  REPORT");
        split.report().forEach(P08WorkflowsTest::print);
        System.out.println("  HUMAN REVIEW");
        split.humanReview().forEach(P08WorkflowsTest::print);
        assertThat(split.report()).hasSize(4);
        assertThat(split.humanReview()).extracting(Finding::claimId).containsExactly("CLM-2105");
    }

    @Test
    void stage4_selfReview_vs_freshReviewer_perClaimPlusCrossClaim() {
        String criteria = ReviewCriteria.explicit(TONE_OFF);
        QaReviewer traced = new QaReviewer(model);

        banner("STAGE 4a - SIMULATION: the conversation that approved CLM-2104 reviews its own decision");
        StepResult self = traced.selfReview(decision("QA-04"), criteria);
        System.out.println("  self-review: " + self.findings().size() + " findings - " + self.carryForward());

        banner("STAGE 4b - a fresh reviewer: new conversation, only the case file and the criteria");
        StepResult fresh = traced.review(decision("QA-04"), criteria);
        fresh.findings().forEach(P08WorkflowsTest::print);
        assertThat(self.findings()).isEmpty();
        assertThat(fresh.findings()).extracting(Finding::severity).containsExactly(Severity.CRITICAL);

        banner("STAGE 4c - pass 1: each claim on its own (parallel); pass 2: one look across all claims");
        MultiPass passes = new QaReviewer(quiet).multiPass(DECISIONS, criteria);
        System.out.println("  per-claim findings: " + tags(passes.perClaim()));
        System.out.println("  cross-claim table sent:\n    " + quiet.lastPrompt().getUserMessage().getText()
                .lines().takeWhile(l -> !l.startsWith("Your response")).filter(l -> !l.isBlank())
                .reduce((a, b) -> a + "\n    " + b).orElse(""));
        passes.crossClaim().forEach(P08WorkflowsTest::print);
        assertThat(tags(passes.perClaim())).doesNotContain("duplicate-invoice");
        assertThat(passes.crossClaim()).singleElement()
                .satisfies(f -> assertThat(f.claimId()).isEqualTo("CLM-2102, CLM-2106"));
    }

    @Test
    void stage5_evaluatorOptimizer_forADecisionLetter() {
        LetterOptimizer optimizer = new LetterOptimizer(model);

        banner("STAGE 5a - CLM-2102 corrected payout letter: draft, check, redraft until it passes");
        Result passed = optimizer.write(new LetterFacts("CLM-2102", "Tom Barker", new BigDecimal("4800"),
                new BigDecimal("250"), new BigDecimal("4550"), LocalDate.of(2026, 12, 18)));
        printRounds(passed);
        assertThat(passed.status()).isEqualTo(Status.PASSED);
        assertThat(passed.rounds()).hasSize(2);
        assertThat(passed.rounds().get(0).check().problems()).hasSize(4);

        banner("STAGE 5b - CLM-2106: the payment date is not known, so no rewrite can satisfy criterion 3");
        Result stuck = optimizer.write(new LetterFacts("CLM-2106", "Hassan Ali", new BigDecimal("4800"),
                new BigDecimal("250"), new BigDecimal("4550"), null));
        printRounds(stuck);
        assertThat(stuck.status()).isEqualTo(Status.ROUND_LIMIT);
        assertThat(stuck.rounds()).hasSize(LetterOptimizer.MAX_ROUNDS);
        assertThat(stuck.letter()).doesNotContain("will arrive on"); // it did not invent a date to pass the check
        tracer.printTotals();
    }

    // ------------------------------------------------------------------ helpers

    private static void printRounds(Result result) {
        result.rounds().forEach(r -> System.out.println("  round " + r.number() + ": " + r.draft() + "\n    check: "
                + (r.check().passed() ? "PASSED" : r.check().problems())));
        System.out.println("  -> " + result.status() + " after " + result.rounds().size() + " round(s)");
    }

    private static void print(Finding f) {
        System.out.printf(Locale.ROOT, "  [%-8s] %-20s %-9s %s | fix: %s | #%s conf=%.2f%n", f.severity(), f.claimId(),
                f.location(), f.issue(), f.suggestedFix(), f.patternTag(), f.confidence());
    }

    private static boolean isReal(Finding f) {
        return P08Data.REAL_PROBLEMS.contains(f.claimId() + " " + f.patternTag());
    }

    private static List<String> tags(List<Finding> findings) {
        return findings.stream().map(Finding::patternTag).toList();
    }

    private static ClosedDecision decision(String decisionId) {
        return DECISIONS.stream().filter(d -> d.decisionId().equals(decisionId)).findFirst().orElseThrow();
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
