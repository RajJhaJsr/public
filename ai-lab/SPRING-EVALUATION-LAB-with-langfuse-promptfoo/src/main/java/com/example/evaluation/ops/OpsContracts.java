package com.example.evaluation.ops;

import com.example.evaluation.Contracts.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.Map;

/** Persistent artifacts double as the HTTP API. IDs and statuses stay visible for teaching. */
public final class OpsContracts {
    private OpsContracts() {}
    public record DatasetItem(String id, SupportTask task, String referenceReply, List<String> tags,
                              String labelStatus, String sourceTraceId, String reviewedBy) {}
    public record DatasetSnapshot(String name, String version, String createdAt, String description,
                                  List<DatasetItem> items) {}
    public record DatasetView(DatasetSnapshot dataset, String sha256) {}
    public record DatasetLink(String datasetId, Map<String, String> itemIds, String sha256) {}

    public record Variant(@Pattern(regexp="local:v[12]|langfuse:([1-9][0-9]*|production)") String promptRef,
                          @Size(max=120) @Pattern(regexp="[a-zA-Z0-9._:/-]+") String model,
                          @Pattern(regexp="reply-v1|reply-v2|omit-refund-v0") String agentVersion) {
        public Variant {
            if (promptRef == null) promptRef = "local:v1";
            if (agentVersion == null) agentVersion = "reply-v1";
        }
    }
    public record ExperimentRequest(@NotBlank @Size(max=100) String name,
                                    @NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String datasetVersion,
                                    @Valid @NotNull Variant variant) {}
    public record TrafficRequest(@Valid @NotNull SupportTask task, @Valid @NotNull Variant variant) {}
    public record SingleCaseRequest(@NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String datasetVersion,
                                    @Valid @NotNull Variant variant,
                                    @Pattern(regexp="[a-zA-Z0-9_-]{1,100}") String runId) {}
    public record PromptSnapshot(String ref, String name, int version, String sha256, String text, String source) {}
    public record Usage(Long inputTokens, Long outputTokens, Double estimatedCostUsd) {}
    public record SpanView(String traceId, String spanId, String parentSpanId, String name, String kind,
                           long startEpochNanos, long endEpochNanos, String status, Map<String, Object> attributes) {}
    public record TraceRecord(String id, String observationId, String createdAt, String mode, String environment,
                              Variant variant, PromptSnapshot prompt, SupportTask task, String draft,
                              String evaluationStatus, EvaluationReport evaluation, String error,
                              long responseLatencyMs) {}
    public record TraceView(TraceRecord trace, List<SpanView> spans, List<Annotation> annotations) {}
    public record CaseRun(String caseId, String traceId, String output, EvaluationReport evaluation,
                          String error, long latencyMs, Usage usage) {}
    public record Experiment(String id, String name, String createdAt, String mode, String datasetVersion,
                             String datasetSha256, String evaluatorFingerprint, String judgeModel,
                             String release, String codeFingerprint, Variant variant, PromptSnapshot prompt, List<CaseRun> cases) {}
    public record AnnotationRequest(@NotBlank @Size(max=100) String reviewer, @NotNull Boolean acceptable,
                                    @Size(max=8000) String correctedReply, @NotBlank @Size(max=2000) String rationale) {}
    public record Annotation(String id, String traceId, String createdAt, String reviewer, boolean acceptable,
                             String correctedReply, String rationale) {}
    public record PromoteRequest(@NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String baseVersion,
                                 @NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String newVersion,
                                 @NotBlank @Pattern(regexp="[a-zA-Z0-9_-]{1,80}") String itemId,
                                 @Valid @NotNull SupportTask sanitizedTask) {}
    public record CaseDiff(String caseId, String baselineDecision, String candidateDecision,
                           List<String> regressedChecks, String baselineOutput, String candidateOutput) {}
    public record Comparison(boolean passed, List<String> reasons, double baselinePassRate,
                             double candidatePassRate, List<CaseDiff> cases) {}
}
