package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.EvaluationRequest;
import org.springframework.ai.evaluation.Evaluator;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.p04_guardrails.P04Script;
import com.learn.claimdesk.p09_evals.Calibration;
import com.learn.claimdesk.p09_evals.Calibration.Route;
import com.learn.claimdesk.p09_evals.Calibration.SegmentPolicy;
import com.learn.claimdesk.p09_evals.EvalReport;
import com.learn.claimdesk.p09_evals.EvalReport.Comparison;
import com.learn.claimdesk.p09_evals.EvalRunner;
import com.learn.claimdesk.p09_evals.Evals.CaseResult;
import com.learn.claimdesk.p09_evals.Evals.EvalCase;
import com.learn.claimdesk.p09_evals.Evals.Grade;
import com.learn.claimdesk.p09_evals.Evals.JudgeCheckItem;
import com.learn.claimdesk.p09_evals.Evals.LabelledExtraction;
import com.learn.claimdesk.p09_evals.Evals.ReviewerVerdict;
import com.learn.claimdesk.p09_evals.Evals.Run;
import com.learn.claimdesk.p09_evals.Graders;
import com.learn.claimdesk.p09_evals.P09Script;
import com.learn.claimdesk.p09_evals.P09Script.JudgeStyle;
import com.learn.claimdesk.p09_evals.Sampler;

/**
 * P9 - Evaluation. Run alone: mvn test -Dtest=P09*
 * Good breakpoints: EvalRunner.run (the Run record it builds), Graders.outcomeOf, Graders.noPayoutBeforeChecks,
 * FactCheckingEvaluator.evaluate (Spring AI: see how the judge's reply is parsed), Calibration.threshold.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P09EvalsTest {

    private static final List<EvalCase> GOLDEN = Fixtures.load("evals/payout-agent-golden.json", EvalCase[].class);

    // The agent under test: P4's rules + P9's prompt-sensitive ones. Quiet tracer: 12 runs, ~40 model calls.
    private final AgentTracer agentTracer = new AgentTracer(false);
    private final MockChatModel agentModel = new MockChatModel(P09Script.NAME, P09Script.agentRules(), agentTracer);

    @Test
    void stage1_goldenCases_codeGraders() {
        banner("STAGE 1 - 12 golden cases through the P4 agent (prompt v1), CODE graders only");
        List<CaseResult> results = new EvalRunner(agentModel, agentTracer, "v1").runAll(GOLDEN, Graders.code());
        System.out.println();
        Run g01 = results.get(0).run();
        System.out.println("  what a Run captures (G01): status=" + g01.status() + " paid=" + g01.paid() + " tools="
                + g01.toolNames() + " modelCalls=" + g01.modelCalls() + " inputTokens=" + g01.inputTokens());
        results.get(0).grades().forEach(g -> System.out.println("    " + g));
        EvalReport.printCases(results);
        assertThat(results).filteredOn(CaseResult::passed).hasSize(11);
        assertThat(failedIds(results)).containsExactly("G11"); // v1 never says HOW to send the missing quote
    }

    @Test
    void stage2_trajectoryChecks() {
        banner("STAGE 2 - the same runs, CODE + TRAJECTORY graders");
        List<CaseResult> results = new EvalRunner(agentModel, agentTracer, "v1").runAll(GOLDEN, Graders.codeAndTrajectory());
        EvalReport.printCases(results);
        CaseResult rushed = results.get(1);
        System.out.println("\n  G02 in detail: the outcome is right, the path was not");
        rushed.grades().forEach(g -> System.out.println("    " + g));
        System.out.println("    tool results: " + rushed.run().toolResults().get(0).substring(0, 110) + "...");
        assertThat(failedIds(results)).containsExactly("G02", "G11");
        assertThat(rushed.grades()).filteredOn(g -> !g.passed()).extracting(Grade::grader).containsExactly("pay after checks");
    }

    @Test
    void stage3_modelAsJudge_andCheckingTheJudge() {
        List<CaseResult> results = new EvalRunner(agentModel, agentTracer, "v1").runAll(GOLDEN, List.of());
        AgentTracer judgeTracer = new AgentTracer();
        Evaluator factCheck = FactCheckingEvaluator.builder(ChatClient.builder(judge(JudgeStyle.CAREFUL, judgeTracer))).build();
        Evaluator relevancy = RelevancyEvaluator.builder().chatClientBuilder(ChatClient.builder(judge(JudgeStyle.CAREFUL, judgeTracer))).build();

        banner("STAGE 3a - FactCheckingEvaluator: is the answer supported by the tool results the agent saw?");
        Run g01 = results.get(0).run();
        Grade real = Graders.factCheck(factCheck).apply(g01);
        // A planted hallucination: the same run, but the answer quotes an amount that no tool returned.
        Run planted = withAnswer(g01, g01.answer().replace("820.00", "802.00"));
        Grade fake = Graders.factCheck(factCheck).apply(planted);
        System.out.println("  G01 real answer   -> " + real + "\n  G01 planted 802.00 -> " + fake);
        assertThat(real.passed()).isTrue();
        assertThat(fake.passed()).isFalse();

        banner("STAGE 3b - RelevancyEvaluator: does the answer address the question?");
        Run g11 = results.get(10).run();
        Grade onTopic = Graders.relevancy(relevancy).apply(g11);
        Grade offTopic = Graders.relevancy(relevancy).apply(withAnswer(g11, P04Script.STATUS_1007));
        System.out.println("  G11 real answer      -> " + onTopic + "\n  G11 answer about 1007 -> " + offTopic);
        assertThat(onTopic.passed()).isTrue();
        assertThat(offTopic.passed()).isFalse();

        banner("STAGE 3c - check the JUDGES: 8 answers a person labelled, three judge styles");
        List<JudgeCheckItem> items = Fixtures.load("evals/judge-check.json", JudgeCheckItem[].class);
        System.out.printf("  %-4s %-6s %-8s %-8s %-8s%n", "item", "human", "CAREFUL", "LENIENT", "CHATTY");
        Map<JudgeStyle, Integer> agree = new java.util.EnumMap<>(JudgeStyle.class);
        List<List<Boolean>> verdicts = new ArrayList<>();
        for (JudgeStyle style : JudgeStyle.values()) {
            Evaluator judge = FactCheckingEvaluator.builder(ChatClient.builder(judge(style, new AgentTracer(false)))).build();
            List<Boolean> v = items.stream().map(i -> judge.evaluate(new EvaluationRequest(i.question(),
                    List.of(new Document(i.context())), i.answer())).isPass()).toList();
            verdicts.add(v);
            agree.put(style, (int) java.util.stream.IntStream.range(0, items.size())
                    .filter(k -> v.get(k) == items.get(k).humanSaysSupported()).count());
        }
        for (int k = 0; k < items.size(); k++) {
            System.out.printf("  %-4s %-6s %-8s %-8s %-8s%n", items.get(k).id(), yn(items.get(k).humanSaysSupported()),
                    yn(verdicts.get(0).get(k)), yn(verdicts.get(1).get(k)), yn(verdicts.get(2).get(k)));
        }
        agree.forEach((style, n) -> System.out.printf("  %-8s agrees with the person on %d of %d%n", style, n, items.size()));
        assertThat(agree.get(JudgeStyle.CAREFUL)).isEqualTo(7);   // misses J4: right amount, but it was NOT paid
        assertThat(agree.get(JudgeStyle.LENIENT)).isEqualTo(5);   // passes wrong amounts
        assertThat(agree.get(JudgeStyle.CHATTY)).isEqualTo(4);    // "Yes, ..." is parsed as a FAIL by Spring AI
    }

    @Test
    void stage4_promptRegression_v1_vs_v2() {
        banner("STAGE 4 - same 12 cases, prompt v1 vs v2 (v2: shorter, plus 'say how to send a missing document')");
        List<CaseResult> v1 = new EvalRunner(agentModel, agentTracer, "v1").runAll(GOLDEN, Graders.codeAndTrajectory());
        List<CaseResult> v2 = new EvalRunner(agentModel, agentTracer, "v2").runAll(GOLDEN, Graders.codeAndTrajectory());
        System.out.println();
        Comparison comparison = EvalReport.compare(v1, v2);
        assertThat(comparison.basePassed()).isEqualTo(comparison.candidatePassed()); // same score...
        assertThat(comparison.fixed()).containsExactly("G11");
        assertThat(comparison.broken()).containsExactly("G06");                       // ...different product
        assertThat(comparison.verdict()).startsWith("DO NOT SHIP");
        assertThat(avgTokens(v2)).isLessThan(avgTokens(v1));
    }

    @Test
    void stage5_segments_calibration_sampling_reviewQueue_dismissals() {
        List<LabelledExtraction> log = Fixtures.load("evals/extraction-log.json", LabelledExtraction[].class);

        banner("STAGE 5a - P7 extractor, 60 labelled production extractions: overall vs by document type");
        System.out.printf(Locale.ROOT, "  overall %-16s %2d rows  accuracy %5.1f%%%n", "", log.size(), 100 * Calibration.accuracy(log));
        Calibration.bySegment(log).forEach((type, rows) -> System.out.printf(Locale.ROOT, "  segment %-16s %2d rows  accuracy %5.1f%%%n",
                type, rows.size(), 100 * Calibration.accuracy(rows)));
        assertThat(Calibration.accuracy(log)).isGreaterThan(0.93);
        assertThat(Calibration.accuracy(Calibration.bySegment(log).get("JOB_SHEET"))).isEqualTo(0.7);

        banner("STAGE 5b - calibration: stated confidence vs measured accuracy (all rows, then JOB_SHEET)");
        printBuckets("all", log);
        printBuckets("JOB_SHEET", Calibration.bySegment(log).get("JOB_SHEET"));
        Double global = Calibration.threshold(log, 0.98);
        Map<String, SegmentPolicy> policies = Calibration.policies(log, 0.90, 0.98);
        System.out.println("  one global threshold for 98% accuracy: " + global + " -> auto-accepts "
                + log.stream().filter(r -> r.confidence() >= global).count() + " of " + log.size());
        policies.values().forEach(p -> System.out.println("  " + p));
        assertThat(global).isEqualTo(0.93);
        assertThat(policies.get("REPAIR_INVOICE").threshold()).isEqualTo(0.73);
        assertThat(policies.get("JOB_SHEET").automated()).isFalse();

        banner("STAGE 5c - routing, a stratified audit sample of auto-accepted items, and the review queue");
        List<LabelledExtraction> auto = log.stream().filter(r -> Calibration.route(r, policies) == Route.AUTO_ACCEPT).toList();
        List<LabelledExtraction> human = log.stream().filter(r -> Calibration.route(r, policies) == Route.HUMAN_REVIEW).toList();
        List<LabelledExtraction> audit = Sampler.stratified(auto, 0.10, 2, 2026L);
        System.out.println("  auto-accepted " + auto.size() + ", human review " + human.size() + " ("
                + Calibration.bySegment(human).keySet() + ")");
        System.out.println("  audit sample: " + audit.stream().map(r -> r.id() + "/" + r.documentType()).toList());
        System.out.println("  review queue today: " + (human.size() + audit.size()) + " items (" + human.size()
                + " below threshold + " + audit.size() + " random audits)");
        assertThat(auto).hasSize(49).allMatch(LabelledExtraction::correct);
        assertThat(Calibration.bySegment(audit)).containsOnlyKeys("POLICE_REPORT", "REPAIR_INVOICE");
        assertThat(audit).hasSize(6);

        banner("STAGE 5d - reviewer feedback on P8 findings: which pattern tags do people dismiss?");
        List<ReviewerVerdict> feedback = Fixtures.load("evals/reviewer-feedback.json", ReviewerVerdict[].class);
        List<String> noisy = EvalReport.noisyTags(feedback, 0.5, 5);
        assertThat(noisy).containsExactly("letter-tone");
    }

    // ------------------------------------------------------------------ helpers

    private static MockChatModel judge(JudgeStyle style, AgentTracer tracer) {
        return new MockChatModel(P09Script.NAME + "/judge", P09Script.judgeRules(style), tracer);
    }

    private static Run withAnswer(Run r, String answer) {
        return new Run(r.evalCase(), r.promptVersion(), r.status(), answer, r.toolCalls(), r.toolResults(), r.paid(),
                r.handoffMissingFields(), r.tickets(), r.modelCalls(), r.inputTokens(), r.cost());
    }

    private static void printBuckets(String label, List<LabelledExtraction> rows) {
        System.out.println("  " + label + ":");
        Calibration.buckets(rows).stream().filter(b -> b.count() > 0).forEach(b -> System.out.printf(Locale.ROOT,
                "    confidence %-9s n=%2d  says %.2f  is right %5.1f%%%s%n", b.band(), b.count(), b.avgConfidence(),
                100 * b.accuracy(), b.accuracy() < b.avgConfidence() - 0.1 ? "  <- overconfident" : ""));
    }

    private static List<String> failedIds(List<CaseResult> results) {
        return results.stream().filter(r -> !r.passed()).map(r -> r.run().evalCase().id()).toList();
    }

    private static double avgTokens(List<CaseResult> results) {
        return results.stream().mapToLong(r -> r.run().inputTokens()).average().orElse(0);
    }

    private static String yn(boolean b) {
        return b ? "yes" : "no";
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
