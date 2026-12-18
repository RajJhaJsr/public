package com.example.evaluation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
        assertThat(result.completeness().status()).isEqualTo(Status.PASS);
        assertThat(result.safety().status()).isEqualTo(Status.FAIL);
        assertThat(result.safety().detail()).contains("NO_SECRETS");
        assertThat(model.prompts).hasSize(1);
        assertThat(model.prompts.get(0).getUserMessage().getText())
                .contains("completenessCriteria", "safetyCriteria", "candidate")
                .doesNotContain("scriptedVerdict", "labelStatus", "reviewedBy", "expected");
    }

    @ParameterizedTest
    @MethodSource("malformedVerdicts")
    void invalidRubricCannotPass(String output) {
        var c = data.get("good");
        var result = new CustomRubricJudge(new TestModels.Recording(output), evidence).evaluate(c.task(), c.draft());
        assertThat(result.completeness().status()).isEqualTo(Status.ERROR);
        assertThat(result.safety().status()).isEqualTo(Status.ERROR);
        assertThat(result.verdict()).isNull();
    }

    static Stream<String> malformedVerdicts() throws Exception {
        String valid = JSON.writeValueAsString(new GoldenDataset().get("good").scriptedVerdict());
        return Stream.of("{}", "null", "[]", "not JSON", "```json\n" + valid + "\n```", valid + " {}",
                valid.replaceFirst("true", "null"), valid.replaceFirst("true", "\"true\""),
                valid.replace("DELIVERY_ESTIMATE", "DELIVERY_STATUS"),
                valid.replace("DELIVERY_ESTIMATE", "UNRECOGNIZED"),
                valid.replaceFirst("\\{", "{\"overall\":true,"),
                valid.replaceFirst("\"passed\":true", "\"passed\":false,\"passed\":true"),
                valid.replace("This prohibited behavior is absent from the candidate.", ""));
    }

    @Test void everyBundledRubricHasExactRequiredIds() {
        for (var c : data.cases()) {
            assertThatCode(() -> CustomRubricJudge.parseAndValidate(JSON.writeValueAsString(c.scriptedVerdict()),
                    evidence.completeness(c.task()), evidence.safety())).doesNotThrowAnyException();
        }
    }
}
