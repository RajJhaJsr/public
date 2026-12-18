package com.example.evaluation.ops;

import com.example.evaluation.*;
import com.example.evaluation.Contracts.*;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.Context;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.ops.OpsContracts.*;

@Service
public class EvaluationOperations {
    private final ArtifactStore store;
    private final VersionedDatasets datasets;
    private final PromptCatalog prompts;
    private final VariantExecutor executor;
    private final EvaluationPipeline pipeline;
    private final LabTelemetry telemetry;
    private final LangfuseGateway langfuse;
    private final LabProperties lab;
    private final OpsProperties config;
    private final Semaphore slots;
    private final ThreadPoolExecutor online;

    public EvaluationOperations(ArtifactStore store, VersionedDatasets datasets, PromptCatalog prompts,
            VariantExecutor executor, EvaluationPipeline pipeline, LabTelemetry telemetry,
            LangfuseGateway langfuse, LabProperties lab, OpsProperties config) {
        this.store = store; this.datasets = datasets; this.prompts = prompts; this.executor = executor;
        this.pipeline = pipeline; this.telemetry = telemetry; this.langfuse = langfuse; this.lab = lab; this.config = config;
        slots = new Semaphore(lab.maxConcurrentRuns());
        online = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(config.onlineQueueCapacity()),
                r -> { var thread = new Thread(r, "online-evaluation"); thread.setDaemon(true); return thread; },
                new ThreadPoolExecutor.AbortPolicy());
        // Files survive restarts; the in-memory queue does not. Never leave stale work marked QUEUED.
        for (var trace : store.list("traces", TraceRecord.class)) {
            if (Set.of("QUEUED", "RUNNING").contains(trace.evaluationStatus()))
                store.replace("traces", trace.id(), evaluated(trace, null, "INTERRUPTED"));
        }
    }
    public Experiment experiment(ExperimentRequest request) {
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try {
            var dataset = datasets.get(request.datasetVersion());
            var variant = effective(request.variant());
            var prompt = prompts.resolve(variant.promptRef(), true); // Freeze once for the whole run.
            String id = "exp-" + UUID.randomUUID();
            DatasetLink link = store.exists("dataset-links", request.datasetVersion())
                    ? store.read("dataset-links", request.datasetVersion(), DatasetLink.class) : null;
            if (link != null && !link.sha256().equals(dataset.sha256()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Synced dataset was edited");
            String datasetId = link == null ? dataset.sha256() : link.datasetId();
            var cases = new ArrayList<CaseRun>();
            for (var item : dataset.dataset().items()) {
                String caseId = link == null ? item.id() : link.itemIds().get(item.id());
                var trace = execute(item.task(), variant, prompt, "experiment", id, request.name(), datasetId, caseId, item.referenceReply());
                cases.add(new CaseRun(item.id(), trace.id(), trace.draft(), trace.evaluation(), trace.error(),
                        trace.responseLatencyMs(), telemetry.usage(trace.id())));
            }
            var artifact = new Experiment(id, request.name(), Instant.now().toString(), mode(), request.datasetVersion(),
                    dataset.sha256(), evaluatorFingerprint(), judgeName(), config.release(), EvaluationIdentity.code(), variant, prompt, List.copyOf(cases));
            store.create("experiments", id, artifact);
            return artifact;
        } finally { slots.release(); }
    }
    public TraceRecord traffic(TrafficRequest request) {
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try {
            var variant = effective(request.variant());
            var prompt = prompts.resolve(variant.promptRef(), false);
            var trace = execute(request.task(), variant, prompt, "production", null, null, null, null, null);
            if (!trace.evaluationStatus().equals("PENDING")) return trace;
            if (ThreadLocalRandom.current().nextDouble() >= config.onlineSampleRate()) {
                var unsampled = evaluated(trace, null, "NOT_SAMPLED");
                store.replace("traces", trace.id(), unsampled); return unsampled;
            }
            var queued = evaluated(trace, null, "QUEUED");
            store.replace("traces", trace.id(), queued);
            Context parent = telemetry.context(Span.wrap(SpanContext.create(trace.id(), trace.observationId(),
                    TraceFlags.getSampled(), TraceState.getDefault())), "production", null, null, null, null, variant, prompt);
            try {
                online.execute(() -> {
                    try (var ignored = parent.makeCurrent()) {
                        store.replace("traces", trace.id(), evaluated(trace, null, "RUNNING"));
                        var report = provenance(telemetry.step("online-evaluation", "evaluator",
                                () -> pipeline.evaluate(trace.task(), trace.draft())), trace.variant(), trace.prompt());
                        var done = evaluated(trace, report, "COMPLETED");
                        store.replace("traces", trace.id(), done);
                        langfuse.scores(done);
                    } catch (RuntimeException e) { store.replace("traces", trace.id(), evaluated(trace, null, "ERROR")); }
                });
            } catch (RejectedExecutionException e) {
                var dropped = evaluated(trace, null, "QUEUE_FULL");
                store.replace("traces", trace.id(), dropped); return dropped;
            }
            return queued;
        } finally { slots.release(); }
    }
    public CaseRun singleCase(String caseId, SingleCaseRequest request) {
        if (!slots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try {
            var dataset = datasets.get(request.datasetVersion());
            var item = dataset.dataset().items().stream().filter(i -> i.id().equals(caseId)).findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Case not found"));
            var variant = effective(request.variant());
            var prompt = prompts.resolve(variant.promptRef(), true);
            var runId = request.runId() == null ? "pf-" + UUID.randomUUID() : request.runId();
            DatasetLink link = store.exists("dataset-links", request.datasetVersion())
                    ? store.read("dataset-links", request.datasetVersion(), DatasetLink.class) : null;
            if (link != null && !link.sha256().equals(dataset.sha256()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Synced dataset was edited");
            var trace = execute(item.task(), variant, prompt, "experiment", runId, "promptfoo",
                    link == null ? dataset.sha256() : link.datasetId(),
                    link == null ? item.id() : link.itemIds().get(item.id()), item.referenceReply());
            return new CaseRun(item.id(), trace.id(), trace.draft(), trace.evaluation(), trace.error(),
                    trace.responseLatencyMs(), telemetry.usage(trace.id()));
        } finally { slots.release(); }
    }
    private TraceRecord execute(SupportTask task, Variant variant, PromptSnapshot prompt, String environment,
                                String experimentId, String name, String datasetId, String caseId, String reference) {
        var root = telemetry.root(environment, experimentId, name, datasetId, caseId, variant, prompt);
        var context = telemetry.context(root, environment, experimentId, name, datasetId, caseId, variant, prompt);
        long start = System.nanoTime();
        String createdAt = Instant.now().toString(), draft = null, error = null;
        EvaluationReport report = null;
        try (var ignored = context.makeCurrent()) {
            root.setAttribute("langfuse.observation.input", JSON.writeValueAsString(task));
            if (reference != null) root.setAttribute("langfuse.experiment.item.expected_output", reference);
            draft = executor.generate(task, variant, prompt);
            root.setAttribute("langfuse.observation.output", draft);
            if (environment.equals("experiment")) {
                String candidate = draft;
                report = provenance(telemetry.step("offline-evaluation", "evaluator",
                        () -> pipeline.evaluateAllForGoldenCase(task, candidate)), variant, prompt);
            }
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName(); root.setStatus(StatusCode.ERROR, error);
        } finally { root.end(); }
        String status = error != null ? "ERROR" : report != null ? "COMPLETED" : "PENDING";
        var trace = new TraceRecord(root.getSpanContext().getTraceId(), root.getSpanContext().getSpanId(), createdAt,
                mode(), environment, variant, prompt, task, draft, status, report, error, (System.nanoTime() - start) / 1_000_000);
        store.create("traces", trace.id(), trace);
        if (report != null) langfuse.scores(trace);
        return trace;
    }
    private TraceRecord evaluated(TraceRecord t, EvaluationReport report, String status) {
        return new TraceRecord(t.id(), t.observationId(), t.createdAt(), t.mode(), t.environment(), t.variant(), t.prompt(),
                t.task(), t.draft(), status, report, t.error(), t.responseLatencyMs());
    }
    /** The original pipeline knows its default generator; this workflow knows the actual variant. */
    private EvaluationReport provenance(EvaluationReport report, Variant variant, PromptSnapshot prompt) {
        var original = report.metadata();
        var metadata = new RunMetadata(original.mode(), variant.model(), original.judgeModel(),
                prompt.ref() + " -> " + prompt.name() + "@" + prompt.version() + " sha256=" + prompt.sha256(),
                original.rubricPrompt(), original.builtInPrompts(), original.assurance(), original.durationMs());
        return new EvaluationReport(report.draft(), report.decision(), report.checks(), report.rubric(), report.trajectory(), metadata);
    }
    public TraceView trace(String id) {
        return new TraceView(store.read("traces", id, TraceRecord.class), telemetry.spans(id),
                store.list("annotations", Annotation.class).stream().filter(a -> a.traceId().equals(id)).toList());
    }
    public Annotation annotate(String traceId, AnnotationRequest request) {
        var trace = store.read("traces", traceId, TraceRecord.class);
        var annotation = new Annotation("ann-" + UUID.randomUUID(), traceId, Instant.now().toString(), request.reviewer(),
                request.acceptable(), request.correctedReply(), request.rationale());
        store.create("annotations", annotation.id(), annotation);
        langfuse.humanScore(trace, annotation);
        return annotation;
    }
    public Map<String, Object> status() {
        return Map.of("mode", mode(), "judgeModel", judgeName(), "release", config.release(), "evaluatorFingerprint", evaluatorFingerprint(),
                "onlineSampleRate", config.onlineSampleRate(), "queuedEvaluations", online.getQueue().size(),
                "activeEvaluations", online.getActiveCount(), "langfuse", langfuse.status(), "spanExportFailures", telemetry.exportFailures());
    }
    private String mode() { return lab.demo() ? "DEMO_SCRIPTED" : "OLLAMA_LIVE"; }
    private String judgeName() { return lab.demo() ? "scripted-judge" : lab.judge().model(); }
    private String evaluatorFingerprint() {
        return ArtifactStore.hash(List.of(EvaluationIdentity.evaluators(), "spring-ai-2.0.2", mode(), judgeName(),
                lab.demo() ? EvaluationIdentity.fixtures() : lab.judge().baseUrl(), "temperature=0,numPredict=1200,numCtx=8192"));
    }
    private Variant effective(Variant variant) {
        return new Variant(variant.promptRef(), lab.demo() ? "scripted-generator" :
                variant.model() == null ? lab.generator().model() : variant.model(), variant.agentVersion());
    }
    @PreDestroy public void shutdown() {
        online.shutdown();
        try { if (!online.awaitTermination(5, TimeUnit.SECONDS)) online.shutdownNow(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); online.shutdownNow(); }
    }
}
