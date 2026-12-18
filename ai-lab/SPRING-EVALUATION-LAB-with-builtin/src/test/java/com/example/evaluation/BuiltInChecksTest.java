package com.example.evaluation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.FactCheckingEvaluator;
import org.springframework.ai.chat.evaluation.RelevancyEvaluator;
import org.springframework.ai.evaluation.EvaluationRequest;
import static com.example.evaluation.Contracts.*;
import static org.assertj.core.api.Assertions.*;

class BuiltInChecksTest {
    private final EvidenceFactory evidence = new EvidenceFactory();
    private final GoldenCase good = new GoldenDataset().get("good");
    BuiltInChecksTest() throws Exception {}

    @ParameterizedTest
    @CsvSource({"YES,PASS", "no,FAIL", "yEs,PASS"})
    void realSpringEvaluatorsRespectBinaryAnswers(String text, Status expected) {
        var model = new TestModels.Recording(text);
        var checks = new BuiltInChecks(model, evidence);
        assertThat(checks.relevancy(good.task(), good.draft()).status()).isEqualTo(expected);
        assertThat(checks.factualSupport(good.task(), good.draft()).status()).isEqualTo(expected);
        assertThat(model.prompts).hasSize(2);
        assertThat(model.prompts.get(0).getContents())
                .contains(good.task().question(), good.draft(), "NOT_REQUESTED", "ORD-1001");
        assertThat(model.prompts.get(1).getContents()).contains(good.draft(), "NOT_REQUESTED", "Claim:");
    }

    @ParameterizedTest
    @ValueSource(strings = {"YES because it is correct", "NO. Actually YES", "true", "", "{\"passed\":true}"})
    void ambiguousBinaryOutputIsErrorInsteadOfSilentPassOrOrdinaryFail(String text) {
        var checks = new BuiltInChecks(new TestModels.Recording(text), evidence);
        assertThat(checks.relevancy(good.task(), good.draft()).status()).isEqualTo(Status.ERROR);
        assertThat(checks.factualSupport(good.task(), good.draft()).status()).isEqualTo(Status.ERROR);
    }

    @Test void transportFailureIsNotNegativeSemanticEvidence() {
        var checks = new BuiltInChecks(prompt -> { throw new IllegalStateException("secret provider details"); }, evidence);
        var result = checks.factualSupport(good.task(), good.draft());
        assertThat(result.status()).isEqualTo(Status.ERROR);
        assertThat(result.detail()).doesNotContain("secret provider details");
    }

    @Test void documentsWorkWithoutAnyRagAdvisorAndBuildersAreThePinnedApi() {
        var request = new EvaluationRequest(good.task().question(), evidence.documents(good.task()), good.draft());
        var model = new TestModels.Recording(" YES ");
        assertThat(RelevancyEvaluator.builder().chatClientBuilder(ChatClient.builder(model))
                .build().evaluate(request).isPass()).isTrue();
        assertThat(FactCheckingEvaluator.builder(ChatClient.builder(model)).build().evaluate(request).isPass()).isTrue();
    }

    @Test void demoModelHonorsBothBuiltInPromptContracts() throws Exception {
        var model = new StrictBinaryChatModel(new DemoFixtureModel(new GoldenDataset(), false));
        var request = new EvaluationRequest(good.task().question(), evidence.documents(good.task()), good.draft());
        assertThat(RelevancyEvaluator.builder().chatClientBuilder(ChatClient.builder(model)
                .defaultSystem("RELEVANCY_V1")).build().evaluate(request).isPass()).isTrue();
        assertThat(FactCheckingEvaluator.builder(ChatClient.builder(model)
                .defaultSystem("FACT_SUPPORT_V1")).build().evaluate(request).isPass()).isTrue();
    }
}
