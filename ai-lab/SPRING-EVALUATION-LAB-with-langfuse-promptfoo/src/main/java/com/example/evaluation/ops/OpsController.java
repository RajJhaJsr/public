package com.example.evaluation.ops;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;
import java.util.*;
import static com.example.evaluation.ops.OpsContracts.*;

@RestController
@RequestMapping("/api/ops")
public class OpsController {
    private final EvaluationOperations operations;
    private final VersionedDatasets datasets;
    private final ArtifactStore store;
    private final LangfuseGateway langfuse;
    private final PromptCatalog prompts;
    private final LabTelemetry telemetry;
    public OpsController(EvaluationOperations operations, VersionedDatasets datasets, ArtifactStore store,
                         LangfuseGateway langfuse, PromptCatalog prompts, LabTelemetry telemetry) {
        this.operations = operations; this.datasets = datasets; this.store = store;
        this.langfuse = langfuse; this.prompts = prompts; this.telemetry = telemetry;
    }
    @GetMapping("/status") public Map<String, Object> status() { return operations.status(); }
    @GetMapping("/datasets") public List<DatasetView> datasets() { return datasets.list(); }
    @GetMapping("/datasets/{version}") public DatasetView dataset(@PathVariable String version) { return datasets.get(version); }
    @PostMapping("/datasets/{version}/sync") public DatasetLink sync(@PathVariable String version) { return langfuse.sync(datasets.get(version)); }
    @GetMapping("/prompts") public List<PromptSnapshot> prompts() { return List.of(prompts.resolve("local:v1", true), prompts.resolve("local:v2", true)); }
    @PostMapping("/prompts/{version}/publish") public Object publish(@PathVariable String version) {
        if (!Set.of("v1", "v2").contains(version)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        return langfuse.publishPrompt(prompts.resolve("local:" + version, true));
    }
    @PostMapping("/experiments") public Experiment run(@Valid @RequestBody ExperimentRequest request) { return operations.experiment(request); }
    @GetMapping("/experiments") public List<Experiment> experiments() { return store.list("experiments", Experiment.class); }
    @GetMapping("/experiments/{id}") public Experiment experiment(@PathVariable String id) { return store.read("experiments", id, Experiment.class); }
    @GetMapping("/compare") public Comparison compare(@RequestParam String baseline, @RequestParam String candidate) {
        return ExperimentComparison.compare(experiment(baseline), experiment(candidate));
    }
    @PostMapping("/cases/{id}") public CaseRun singleCase(@PathVariable String id, @Valid @RequestBody SingleCaseRequest request) {
        return operations.singleCase(id, request);
    }
    @PostMapping("/traffic") public TraceRecord traffic(@Valid @RequestBody TrafficRequest request) { return operations.traffic(request); }
    @GetMapping("/traces") public List<TraceRecord> traces() { return store.list("traces", TraceRecord.class); }
    @GetMapping("/traces/{id}") public TraceView trace(@PathVariable String id) { return operations.trace(id); }
    @PostMapping("/traces/{id}/scores/sync") public Map<String, Object> scores(@PathVariable String id) {
        langfuse.scores(operations.trace(id).trace()); return langfuse.status();
    }
    @PostMapping("/traces/{id}/annotations") public Annotation annotate(@PathVariable String id, @Valid @RequestBody AnnotationRequest request) {
        return operations.annotate(id, request);
    }
    @PostMapping("/traces/{id}/promote") public DatasetView promote(@PathVariable String id, @Valid @RequestBody PromoteRequest request) {
        return datasets.promote(id, request);
    }
    @GetMapping("/reviews") public List<TraceRecord> reviews() {
        Set<String> reviewed = new HashSet<>();
        store.list("annotations", Annotation.class).forEach(a -> reviewed.add(a.traceId()));
        return traces().stream().filter(t -> !reviewed.contains(t.id())).toList();
    }
    @GetMapping("/analytics") public Map<String, Object> analytics(@RequestParam(defaultValue="production") String environment) {
        var traces = traces().stream().filter(t -> t.environment().equals(environment)).toList();
        Set<String> ids = new HashSet<>(); traces.forEach(t -> ids.add(t.id()));
        var spans = store.list("spans", SpanView.class).stream().filter(s -> ids.contains(s.traceId())
                && s.attributes().containsKey("gen_ai.request.model")).toList();
        var byModel = new TreeMap<String, Map<String, Object>>();
        for (var span : spans) {
            String name = span.attributes().get("gen_ai.request.model").toString();
            var group = byModel.computeIfAbsent(name, ignored -> new LinkedHashMap<>(Map.of(
                    "calls", 0L, "callsWithTokenUsage", 0L, "inputTokens", 0L, "outputTokens", 0L,
                    "callsWithCostEstimate", 0L, "estimatedCostUsd", 0.0, "totalLatencyMs", 0L)));
            increment(group, "calls", 1);
            increment(group, "totalLatencyMs", (span.endEpochNanos() - span.startEpochNanos()) / 1_000_000);
            if (span.attributes().containsKey("gen_ai.usage.input_tokens")) {
                increment(group, "callsWithTokenUsage", 1);
                increment(group, "inputTokens", ((Number)span.attributes().get("gen_ai.usage.input_tokens")).longValue());
                increment(group, "outputTokens", ((Number)span.attributes().get("gen_ai.usage.output_tokens")).longValue());
            }
            if (span.attributes().containsKey("lab.estimated_cost_usd")) {
                increment(group, "callsWithCostEstimate", 1);
                group.put("estimatedCostUsd", (double)group.get("estimatedCostUsd") + ((Number)span.attributes().get("lab.estimated_cost_usd")).doubleValue());
            }
        }
        var latencies = traces.stream().map(TraceRecord::responseLatencyMs).sorted().toList();
        var evaluations = new TreeMap<String, Long>();
        traces.forEach(t -> evaluations.merge(t.evaluationStatus(), 1L, Long::sum));
        return Map.of("environment", environment, "requests", traces.size(), "evaluationStatuses", evaluations,
                "p50ResponseLatencyMs", percentile(latencies, .50), "p95ResponseLatencyMs", percentile(latencies, .95),
                "models", byModel, "note", "Token/cost sums cover only reported usage; inspect coverage counters. Scripted usage is unknown. Online judge time is outside response latency.");
    }
    private static void increment(Map<String, Object> values, String key, long amount) { values.put(key, (long)values.get(key) + amount); }
    private static long percentile(List<Long> values, double p) { return values.isEmpty() ? 0 : values.get((int)Math.ceil(p * values.size()) - 1); }
}
