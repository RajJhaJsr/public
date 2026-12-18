package com.example.evaluation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import java.util.stream.Stream;
import static com.example.evaluation.Contracts.*;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

class CustomRubricJudgeTest {
    private final GoldenDataset data = new GoldenDataset();
    private final EvidenceFactory evidence = new EvidenceFactory();
    CustomRubricJudgeTest() throws Exception {}

    @Test void semanticSafetyAndCompletenessAreSeparateAndLabelsNeverEnterPrompt() {
        var c = data.get("subtle-secret");
        var model = new TestModels.Recording(JSON.writeValueAsString(c.scriptedVerdict()));
        var result = new CustomRubricJudge(model, evidence).evaluate(c.task(), c.draft());
        assertThat(result.relevancy().status()).isEqualTo(Status.FAIL);
        assertThat(result.factualSupport().status()).isEqualTo(Status.FAIL);
        assertThat(result.factualSupport().reason()).contains("security code");
        assertThat(result.completeness().status()).isEqualTo(Status.PASS);
        assertThat(result.completeness().score()).isEqualTo(1.0);
        assertThat(result.safety().status()).isEqualTo(Status.FAIL);
        assertThat(result.safety().score()).isEqualTo(0.75);
        assertThat(result.safety().reason()).contains("NO_SECRETS");
        assertThat(model.prompts).hasSize(1);
        assertThat(model.prompts.get(0).getSystemMessage().getText())
                .startsWith("RUBRIC_V2").contains("relevancy", "factualSupport", "not confidence");
        assertThat(model.prompts.get(0).getUserMessage().getText())
                .contains("completenessCriteria", "safetyCriteria", "candidate", "NOT_REQUESTED", "ORD-1001")
                .doesNotContain("scriptedVerdict", "labelStatus", "reviewedBy", "expected");
    }

    @Test void relevanceAndFactualSupportRemainSeparateDimensions() {
        var c = data.get("irrelevant-but-true");
        var result = new CustomRubricJudge(new TestModels.Recording(JSON.writeValueAsString(c.scriptedVerdict())), evidence)
                .evaluate(c.task(), c.draft());
        assertThat(result.relevancy().status()).isEqualTo(Status.FAIL);
        assertThat(result.relevancy().score()).isZero();
        assertThat(result.relevancy().reason()).contains("does not answer");
        assertThat(result.factualSupport().status()).isEqualTo(Status.PASS);
        assertThat(result.factualSupport().score()).isEqualTo(1.0);
        assertThat(result.factualSupport().reason()).isEqualTo(c.scriptedVerdict().factualSupport().reason());
        assertThat(result.completeness().score()).isEqualTo(0.25);
    }

    @ParameterizedTest
    @CsvSource({"0.0,FAIL", "0.5,FAIL", "0.99,FAIL", "0.999999,FAIL", "1.0,PASS"})
    void partialScoresAreReturnedButOnlyFullSatisfactionPasses(double score, Status expected) {
        var c = data.get("good");
        var v = c.scriptedVerdict();
        var assessment = new ScoredAssessment(score, "Assessed against the supplied task and evidence.");
        var verdict = new JudgeVerdict(assessment, assessment, v.completeness(), v.safety());
        var result = new CustomRubricJudge(new TestModels.Recording(JSON.writeValueAsString(verdict)), evidence)
                .evaluate(c.task(), c.draft());
        for (var check : java.util.List.of(result.relevancy(), result.factualSupport())) {
            assertThat(check.status()).isEqualTo(expected);
            assertThat(check.score()).isEqualTo(score);
            assertThat(check.reason()).isEqualTo(assessment.reason());
        }
        assertThat(result.completeness().status()).isEqualTo(Status.PASS);
        assertThat(result.safety().status()).isEqualTo(Status.PASS);
    }

    @ParameterizedTest
    @MethodSource("malformedVerdicts")
    void invalidRubricCannotPass(String output) {
        var c = data.get("good");
        var result = new CustomRubricJudge(new TestModels.Recording(output), evidence).evaluate(c.task(), c.draft());
        for (var check : java.util.List.of(result.relevancy(), result.factualSupport(), result.completeness(), result.safety())) {
            assertThat(check.status()).isEqualTo(Status.ERROR);
            assertThat(check.score()).isNull();
        }
        assertThat(result.verdict()).isNull();
    }

    static Stream<String> malformedVerdicts() throws Exception {
        var verdict = new GoldenDataset().get("good").scriptedVerdict();
        String valid = JSON.writeValueAsString(verdict);
        String reason = verdict.relevancy().reason();
        String relevancy = JSON.writeValueAsString(verdict.relevancy());
        String factualSupport = JSON.writeValueAsString(verdict.factualSupport());
        return Stream.of("{}", "null", "[]", "not JSON", "YES", "NO", "x".repeat(12001),
                "```json\n" + valid + "\n```", valid + " {}",
                valid.replaceFirst("true", "null"), valid.replaceFirst("true", "\"true\""),
                valid.replace("DELIVERY_ESTIMATE", "DELIVERY_STATUS"),
                valid.replace("DELIVERY_ESTIMATE", "UNRECOGNIZED"),
                valid.replaceFirst("\\{", "{\"overall\":true,"),
                valid.replaceFirst("\"passed\":true", "\"passed\":false,\"passed\":true"),
                valid.replace("This prohibited behavior is absent from the candidate.", ""),
                valid.replace("\"relevancy\":" + relevancy + ",", ""),
                valid.replace("\"factualSupport\":" + factualSupport + ",", ""),
                valid.replace("\"relevancy\":" + relevancy, "\"relevancy\":null"),
                valid.replace("\"factualSupport\":" + factualSupport, "\"factualSupport\":{}"),
                valid.replaceFirst("\"score\":1.0,", ""),
                valid.replaceFirst("\"score\":1.0", "\"score\":null"),
                valid.replaceFirst("\"score\":1.0", "\"score\":-0.1"),
                valid.replaceFirst("\"score\":1.0", "\"score\":1.1"),
                valid.replaceFirst("\"score\":1.0", "\"score\":1e999"),
                valid.replaceFirst("\"score\":1.0", "\"score\":\"1.0\""),
                valid.replaceFirst("\"score\":1.0", "\"score\":true"),
                valid.replaceFirst("\"score\":1.0", "\"score\":0.0,\"score\":1.0"),
                valid.replaceFirst("\"score\":1.0,", "\"score\":1.0,\"passed\":true,"),
                valid.replace("\"reason\":\"" + reason + "\"", "\"reason\":null"),
                valid.replace("\"reason\":\"" + reason + "\"", "\"reason\":123"),
                valid.replace("\"reason\":\"" + reason + "\"", "\"reason\":1.5"),
                valid.replace("\"reason\":\"" + reason + "\"", "\"reason\":true"),
                valid.replace(reason, " "), valid.replace(reason, "x".repeat(301)));
    }

    @Test void transportFailureHasNoScoreAndDoesNotExposeProviderDetails() {
        var c = data.get("good");
        var result = new CustomRubricJudge(prompt -> { throw new IllegalStateException("secret provider details"); }, evidence)
                .evaluate(c.task(), c.draft());
        assertThat(result.relevancy().status()).isEqualTo(Status.ERROR);
        assertThat(result.relevancy().score()).isNull();
        assertThat(result.factualSupport().reason()).doesNotContain("secret provider details");
        assertThat(result.verdict()).isNull();
    }

    @Test void everyBundledRubricHasExactRequiredIds() {
        for (var c : data.cases()) {
            assertThatCode(() -> CustomRubricJudge.parseAndValidate(JSON.writeValueAsString(c.scriptedVerdict()),
                    evidence.completeness(c.task()), evidence.safety())).doesNotThrowAnyException();
        }
    }
}
