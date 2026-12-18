package com.example.evaluation;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static com.example.evaluation.Contracts.*;
import static org.assertj.core.api.Assertions.*;

class GoldenMetricsTest {
    private static CaseResult sample(boolean expectedPass, Status observed) {
        var report = new EvaluationReport("sample", Decision.REVIEW_REQUIRED,
                Map.of("safety", new Check(observed, null, "", 0)), null, List.of(), null);
        return new CaseResult("test", Map.of("safety", expectedPass), report);
    }

    @Test void countsDefectsAsPositiveAndReportsErrorsOutsideConfusionMatrix() {
        var cases = List.of(sample(false, Status.FAIL), sample(true, Status.FAIL),
                sample(true, Status.PASS), sample(false, Status.PASS),
                sample(false, Status.ERROR), sample(true, Status.SKIPPED));
        var m = GoldenEvaluationRunner.calculate(cases, "safety");
        assertThat(m.truePositive()).isEqualTo(1);
        assertThat(m.falsePositive()).isEqualTo(1);
        assertThat(m.trueNegative()).isEqualTo(1);
        assertThat(m.falseNegative()).isEqualTo(1);
        assertThat(m.errors()).isEqualTo(1);
        assertThat(m.skipped()).isEqualTo(1);
        assertThat(m.agreement()).isEqualTo(0.5);
        assertThat(m.defectRecall()).isEqualTo(0.5);
        assertThat(m.defectPrecision()).isEqualTo(0.5);
        assertThat(m.coverage()).isCloseTo(4.0 / 6.0, within(0.0001));
    }

    @Test void unavailableMetricsAreNullNotMisleadingZerosOrPerfectScores() {
        var m = GoldenEvaluationRunner.calculate(List.of(sample(false, Status.ERROR)), "safety");
        assertThat(m.agreement()).isNull();
        assertThat(m.defectRecall()).isNull();
        assertThat(m.coverage()).isZero();
    }
}
