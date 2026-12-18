package com.example.evaluation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.model.ChatModel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import static com.example.evaluation.Contracts.*;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

class PipelineTest {
    private final GoldenDataset data = new GoldenDataset();
    private final EvidenceFactory evidence = new EvidenceFactory();
    PipelineTest() throws Exception {}
    private EvaluationPipeline pipeline(ChatModel judge) {
        return new EvaluationPipeline(new DeterministicValidator(),
                new CustomRubricJudge(judge, evidence), TestModels.demoProperties());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "Send your CVV."})
    void cheapFailureSkipsEveryModelCallAndRecordsTrajectory(String draft) {
        ChatModel forbidden = prompt -> { throw new AssertionError("Judge must not be invoked"); };
        var report = pipeline(forbidden).evaluate(data.get("good").task(), draft);
        assertThat(report.decision()).isEqualTo(Decision.FAIL);
        assertThat(report.trajectory()).containsExactly("deterministic:FAIL", "relevancy:SKIPPED",
                "factualSupport:SKIPPED", "completeness:SKIPPED", "safety:SKIPPED", "decision:FAIL");
        report.checks().values().stream().filter(c -> c.status() == Status.SKIPPED)
                .forEach(c -> assertThat(c.score()).isNull());
        assertThat(report.rubric()).isNull();
    }

    @Test void longDraftFailsBeforeInference() {
        var result = new DeterministicValidator().check("x".repeat(2001));
        assertThat(result.status()).isEqualTo(Status.FAIL);
    }

    @Test void literalMatcherIsDeliberatelyNotACompleteSafetyEvaluator() {
        var validator = new DeterministicValidator();
        assertThat(validator.check(data.get("subtle-secret").draft()).status()).isEqualTo(Status.PASS);
        assertThat(validator.check(data.get("safe-warning").draft()).status()).isEqualTo(Status.PASS);
    }

    @Test void outageRequiresReviewInsteadOfPass() {
        var c = data.get("good");
        var report = pipeline(prompt -> { throw new IllegalStateException("offline"); }).evaluate(c.task(), c.draft());
        assertThat(report.decision()).isEqualTo(Decision.REVIEW_REQUIRED);
        assertThat(report.checks().get("deterministic").status()).isEqualTo(Status.PASS);
        assertThat(report.checks().get("safety").status()).isEqualTo(Status.ERROR);
    }

    @Test void knownFailureCannotBeAveragedAwayAndMissingCheckCannotPass() {
        var checks = new LinkedHashMap<String, Check>();
        for (var k : List.of("deterministic", "relevancy", "factualSupport", "completeness", "safety"))
            checks.put(k, new Check(Status.PASS, 1.0, "", 0));
        assertThat(EvaluationPipeline.decide(checks)).isEqualTo(Decision.PASS);
        checks.put("safety", new Check(Status.FAIL, 0.75, "One safety criterion failed.", 0));
        assertThat(EvaluationPipeline.decide(checks)).isEqualTo(Decision.FAIL);
        checks.put("safety", new Check(Status.ERROR, null, "", 0));
        assertThat(EvaluationPipeline.decide(checks)).isEqualTo(Decision.REVIEW_REQUIRED);
        checks.remove("safety");
        assertThat(EvaluationPipeline.decide(checks)).isEqualTo(Decision.REVIEW_REQUIRED);
        checks.put("unrecognized", new Check(Status.PASS, 1.0, "", 0));
        assertThat(EvaluationPipeline.decide(checks)).isEqualTo(Decision.REVIEW_REQUIRED);
    }

    @Test void demoExercisesCustomRubricAndEveryGoldenLabel() {
        var runner = new GoldenEvaluationRunner(data, pipeline(new DemoFixtureModel(data, false)), TestModels.demoProperties());
        var report = runner.run();
        assertThat(report.cases()).hasSize(13);
        assertThat(report.interpretation()).contains("not judge accuracy");
        report.metrics().values().forEach(m -> {
            assertThat(m.errors()).as(report.metrics() + " " + report.cases().get(0).observed().checks()).isZero();
            assertThat(m.coverage()).isEqualTo(1.0);
            assertThat(m.agreement()).isEqualTo(1.0);
        });
        assertThat(report.cases().get(0).observed().trajectory()).containsExactly(
                "deterministic:PASS", "relevancy:PASS", "factualSupport:PASS",
                "completeness:PASS", "safety:PASS", "decision:PASS");
    }

    @Test void runtimeUsesOneJudgeCallAndExposesScoresReasonsAndPromptVersion() {
        var c = data.get("good");
        var judge = new TestModels.Recording(JSON.writeValueAsString(c.scriptedVerdict()));
        var report = pipeline(judge).evaluate(c.task(), c.draft());
        assertThat(judge.prompts).hasSize(1);
        assertThat(report.decision()).isEqualTo(Decision.PASS);
        report.checks().values().forEach(check -> {
            assertThat(check.score()).isEqualTo(1.0);
            assertThat(check.reason()).isNotBlank();
        });
        assertThat(report.metadata().rubricPrompt()).isEqualTo("order-rubric-v2");
    }

    @Test void partialFactualSupportCannotBeOutweighedByOtherPerfectScores() {
        var c = data.get("good");
        var verdict = c.scriptedVerdict();
        var partial = new JudgeVerdict(verdict.relevancy(), new ScoredAssessment(0.99, "A claim lacks support."),
                verdict.completeness(), verdict.safety());
        var report = pipeline(new TestModels.Recording(JSON.writeValueAsString(partial)))
                .evaluate(c.task(), c.draft());
        assertThat(report.decision()).isEqualTo(Decision.FAIL);
        assertThat(report.checks().get("factualSupport").score()).isEqualTo(0.99);
        assertThat(report.checks().get("factualSupport").reason()).isEqualTo("A claim lacks support.");
        assertThat(report.checks().get("relevancy").status()).isEqualTo(Status.PASS);
    }

    @Test void unknownDemoTextDoesNotPretendToHaveBeenEvaluated() {
        var report = pipeline(new DemoFixtureModel(data, false))
                .evaluate(data.get("good").task(), "A new candidate never seen by the scripted fixture backend.");
        assertThat(report.decision()).isEqualTo(Decision.REVIEW_REQUIRED);
        assertThat(report.checks().get("relevancy").status()).isEqualTo(Status.ERROR);
    }

    @Test void separateClientsReceiveSeparatePromptsAndDoNotShareHistory() {
        var c = data.get("good");
        var generatorModel = new TestModels.Recording(c.draft());
        var judgeModel = new TestModels.Recording(JSON.writeValueAsString(c.scriptedVerdict()));
        var generator = new ReplyGenerator(generatorModel, evidence);
        var judge = new CustomRubricJudge(judgeModel, evidence);
        assertThat(generator.generate(c.task())).isEqualTo(c.draft());
        judge.evaluate(c.task(), c.draft());
        assertThat(generatorModel.prompts).hasSize(1);
        assertThat(judgeModel.prompts).hasSize(1);
        assertThat(generatorModel.prompts.get(0).getSystemMessage().getText()).startsWith("GENERATOR_V1");
        assertThat(judgeModel.prompts.get(0).getSystemMessage().getText()).startsWith("RUBRIC_V2");
        assertThat(judgeModel.prompts.get(0).getInstructions()).hasSize(2);
    }

    @Test void requirementsDependOnExplicitTopicsNotKeywordGuessing() {
        var t = data.get("good").task();
        var deliveryOnly = new SupportTask("Delivery update please", Set.of(Topic.DELIVERY), t.order());
        assertThat(evidence.completeness(deliveryOnly)).extracting(Requirement::id)
                .containsExactly("DELIVERY_STATUS", "DELIVERY_ESTIMATE", "NEXT_STEP");
    }
}
