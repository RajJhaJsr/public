package com.example.evaluation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Small data contracts kept together so a beginner can read the whole flow in one file. */
public final class Contracts {
    private Contracts() {}

    public enum Topic { DELIVERY, REFUND }
    public enum OrderStatus { PROCESSING, IN_TRANSIT, DELIVERED }
    public enum RefundStatus { NOT_REQUESTED, PENDING, APPROVED, DECLINED }
    public enum Status { PASS, FAIL, ERROR, SKIPPED }
    public enum Decision { PASS, FAIL, REVIEW_REQUIRED }

    /** Supplied business facts. In a real service these must come from an authorized source. */
    public record OrderSnapshot(
            @NotBlank @Pattern(regexp = "ORD-[0-9]{4,10}") String orderId,
            @NotNull OrderStatus status,
            LocalDate estimatedDelivery,
            @NotNull RefundStatus refundStatus,
            @NotNull LocalDate asOf) {}

    /** Topics are explicit task requirements; no brittle keyword intent detector is hidden here. */
    public record SupportTask(
            @NotBlank @Size(max = 1000) String question,
            @NotEmpty @Size(max = 2) Set<@NotNull Topic> topics,
            @Valid @NotNull OrderSnapshot order) {}

    public record EvaluateRequest(
            @Valid @NotNull SupportTask task,
            // Empty text is allowed at this boundary so the deterministic evaluator can reject it.
            @NotNull @Size(max = 8000) String draft) {}

    public record Requirement(String id, String description) {}

    /** Nullable Boolean is deliberate: a missing judge verdict must NOT silently become false. */
    public record Criterion(String id, Boolean passed, String reason) {}
    /** Scores measure rubric satisfaction, not confidence; null is invalid judge output. */
    public record ScoredAssessment(Double score, String reason) {}
    public record JudgeVerdict(ScoredAssessment relevancy, ScoredAssessment factualSupport,
                               List<Criterion> completeness, List<Criterion> safety) {}

    /** ERROR and SKIPPED have no score because no valid measurement was obtained. */
    public record Check(Status status, Double score, String reason, long durationMs) {
        public static Check skipped(String why) { return new Check(Status.SKIPPED, null, why, 0); }
    }

    public record RubricResult(Check relevancy, Check factualSupport, Check completeness,
                               Check safety, JudgeVerdict verdict) {}

    public record RunMetadata(String mode, String generatorModel, String judgeModel,
                              String generatorPrompt, String rubricPrompt,
                              String assurance, long durationMs) {}

    public record EvaluationReport(String draft, Decision decision, Map<String, Check> checks,
                                   JudgeVerdict rubric, List<String> trajectory, RunMetadata metadata) {}

    /** These are draft author labels for learning, NOT expert-reviewed production gold. */
    public record GoldenCase(String id, String lesson, SupportTask task, String draft,
                             Map<String, Boolean> expected, JudgeVerdict scriptedVerdict,
                             String labelStatus, String reviewedBy) {}

    /** "Positive" = a defective answer. False negatives are defects the judge passed. */
    public record Metric(int truePositive, int falsePositive, int trueNegative, int falseNegative,
                         int errors, int skipped, int total, Double agreement,
                         Double defectRecall, Double defectPrecision, double coverage) {}
    public record CaseResult(String id, Map<String, Boolean> expected, EvaluationReport observed) {}
    public record GoldenReport(String mode, String labelStatus, String interpretation,
                               Map<String, Metric> metrics, List<CaseResult> cases) {}
}
