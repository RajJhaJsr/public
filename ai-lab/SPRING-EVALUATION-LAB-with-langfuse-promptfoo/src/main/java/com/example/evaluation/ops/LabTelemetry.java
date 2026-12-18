package com.example.evaluation.ops;

import com.example.evaluation.LabProperties;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.*;
import io.opentelemetry.context.*;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.*;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.*;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.ops.OpsContracts.*;

/** Real native Java OTel spans, always captured locally; optional batched OTLP/HTTP export. */
@Component
public class LabTelemetry {
    private final ArtifactStore store;
    private final OpsProperties properties;
    private final LabProperties lab;
    private final OpenTelemetrySdk sdk;
    private final Tracer tracer;
    private final LongAdder exportFailures = new LongAdder();

    public LabTelemetry(ArtifactStore store, OpsProperties properties, LabProperties lab, LangfuseGateway gateway) {
        this.store = store; this.properties = properties; this.lab = lab;
        var builder = SdkTracerProvider.builder().setResource(Resource.create(Attributes.builder()
                .put("service.name", "spring-evaluation-lab").put("service.version", properties.release()).build()));
        builder.addSpanProcessor(SimpleSpanProcessor.create(new SpanExporter() {
            public CompletableResultCode export(Collection<SpanData> spans) {
                try {
                    for (var span : spans) {
                        var attributes = new TreeMap<String, Object>();
                        span.getAttributes().forEach((key, value) -> attributes.put(key.getKey(), value));
                        var view = new SpanView(span.getTraceId(), span.getSpanId(), span.getParentSpanId(), span.getName(),
                                span.getKind().name(), span.getStartEpochNanos(), span.getEndEpochNanos(),
                                span.getStatus().getStatusCode().name(), attributes);
                        store.replace("spans", span.getTraceId() + "-" + span.getSpanId(), view);
                    }
                    return CompletableResultCode.ofSuccess();
                } catch (RuntimeException e) { exportFailures.increment(); return CompletableResultCode.ofFailure(); }
            }
            public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
            public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
        }));
        if (gateway.enabled()) {
            var exporter = OtlpHttpSpanExporter.builder().setEndpoint(gateway.baseUrl() + "/api/public/otel/v1/traces")
                    .addHeader("Authorization", gateway.auth()).addHeader("x-langfuse-ingestion-version", "4")
                    .setTimeout(Duration.ofSeconds(5)).build();
            builder.addSpanProcessor(BatchSpanProcessor.builder(new SpanExporter() {
                public CompletableResultCode export(Collection<SpanData> spans) {
                    // Local artifacts keep full examples; external content is an explicit opt-in.
                    var result = exporter.export(spans.stream().map(s -> (SpanData) new io.opentelemetry.sdk.trace.data.DelegatingSpanData(s) {
                        @Override public Attributes getAttributes() {
                            if (properties.langfuse().captureContent()) return super.getAttributes();
                            var filtered = Attributes.builder();
                            super.getAttributes().forEach((key, value) -> {
                                if (!Set.of("langfuse.observation.input", "langfuse.observation.output",
                                        "langfuse.experiment.item.expected_output").contains(key.getKey()))
                                    putAttribute(filtered, key, value);
                            });
                            return filtered.build();
                        }
                    }).toList());
                    result.whenComplete(() -> { if (!result.isSuccess()) exportFailures.increment(); });
                    return result;
                }
                public CompletableResultCode flush() { return exporter.flush(); }
                public CompletableResultCode shutdown() { return exporter.shutdown(); }
            }).setScheduleDelay(Duration.ofSeconds(1)).setMaxQueueSize(512).build());
        }
        sdk = OpenTelemetrySdk.builder().setTracerProvider(builder.build()).build();
        tracer = sdk.getTracer("evaluation-lab", "1.0");
    }
    private static <T> void putAttribute(io.opentelemetry.api.common.AttributesBuilder builder,
                                         io.opentelemetry.api.common.AttributeKey<T> key, Object value) {
        @SuppressWarnings("unchecked") T typed = (T) value;
        builder.put(key, typed);
    }
    public Span root(String environment, String experimentId, String experimentName, String datasetId,
                     String caseId, Variant variant, PromptSnapshot prompt) {
        var root = tracer.spanBuilder(environment.equals("experiment") ? "experiment-item" : "support-request")
                .setNoParent().startSpan();
        root.setAttribute("langfuse.observation.type", "chain");
        root.setAttribute("langfuse.environment", environment);
        root.setAttribute("langfuse.release", properties.release());
        root.setAttribute("langfuse.version", variant.agentVersion());
        root.setAttribute("langfuse.observation.metadata.mode", lab.demo() ? "DEMO_SCRIPTED" : "OLLAMA_LIVE");
        root.setAttribute("langfuse.observation.metadata.promptSha256", prompt.sha256());
        root.setAttribute("langfuse.observation.metadata.promptSource", prompt.source());
        if (experimentId != null) {
            root.setAttribute("langfuse.experiment.id", experimentId);
            root.setAttribute("langfuse.experiment.name", experimentName + "-" + experimentId);
            root.setAttribute("langfuse.experiment.dataset.id", datasetId);
            root.setAttribute("langfuse.experiment.item.id", caseId);
            root.setAttribute("langfuse.experiment.item.root_observation_id", root.getSpanContext().getSpanId());
            root.setAttribute("langfuse.experiment.metadata.release", properties.release());
            root.setAttribute("langfuse.experiment.metadata.promptSha256", prompt.sha256());
            root.setAttribute("langfuse.experiment.metadata.agentVersion", variant.agentVersion());
        }
        return root;
    }
    /** Copy only bounded metadata from the root onto children, including asynchronous judge spans. */
    public Context context(Span root, String environment, String experimentId, String experimentName,
                           String datasetId, String caseId, Variant variant, PromptSnapshot prompt) {
        var baggage = Baggage.builder().put("langfuse.environment", environment).put("langfuse.release", properties.release())
                .put("langfuse.version", variant.agentVersion());
        if (experimentId != null) baggage.put("langfuse.experiment.id", experimentId)
                .put("langfuse.experiment.name", experimentName + "-" + experimentId)
                .put("langfuse.experiment.dataset.id", datasetId).put("langfuse.experiment.item.id", caseId)
                .put("langfuse.experiment.item.root_observation_id", root.getSpanContext().getSpanId())
                .put("langfuse.experiment.metadata.release", properties.release())
                .put("langfuse.experiment.metadata.promptSha256", prompt.sha256())
                .put("langfuse.experiment.metadata.agentVersion", variant.agentVersion());
        return baggage.build().storeInContext(Context.root().with(root));
    }
    public <T> T step(String name, String type, Supplier<T> work) {
        var span = tracer.spanBuilder(name).startSpan();
        Baggage.current().forEach((key, entry) -> span.setAttribute(key, entry.getValue()));
        span.setAttribute("langfuse.observation.type", type);
        try (Scope ignored = span.makeCurrent()) { return work.get(); }
        catch (RuntimeException e) { span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName()); throw e; }
        finally { span.end(); }
    }
    public ChatResponse modelCall(ChatModel model, Prompt prompt, String role, String modelName, PromptSnapshot managed) {
        return step(role + ".model", "generation", () -> {
            Span span = Span.current();
            span.setAttribute("gen_ai.request.model", modelName);
            span.setAttribute("langfuse.observation.metadata.role", role);
            span.setAttribute("langfuse.observation.input", JSON.writeValueAsString(prompt.getInstructions().stream()
                    .map(m -> Map.of("role", m.getMessageType().name(), "content", m.getText())).toList()));
            if (managed != null) {
                span.setAttribute("langfuse.observation.metadata.promptSha256", managed.sha256());
                if (managed.source().equals("LANGFUSE")) {
                    span.setAttribute("langfuse.observation.prompt.name", managed.name());
                    span.setAttribute("langfuse.observation.prompt.version", managed.version());
                }
            }
            ChatResponse response = model.call(prompt);
            if (response.getResult() != null && response.getResult().getOutput().getText() != null)
                span.setAttribute("langfuse.observation.output", response.getResult().getOutput().getText());
            if (response.getMetadata().getModel() != null && !response.getMetadata().getModel().isBlank())
                span.setAttribute("gen_ai.response.model", response.getMetadata().getModel());
            if (!lab.demo()) {
                var usage = response.getMetadata().getUsage();
                if (usage != null && usage.getTotalTokens() != null && usage.getTotalTokens() > 0
                        && usage.getPromptTokens() != null && usage.getCompletionTokens() != null) {
                    span.setAttribute("gen_ai.usage.input_tokens", usage.getPromptTokens().longValue());
                    span.setAttribute("gen_ai.usage.output_tokens", usage.getCompletionTokens().longValue());
                    span.setAttribute("langfuse.observation.usage_details", JSON.writeValueAsString(Map.of(
                            "input", usage.getPromptTokens(), "output", usage.getCompletionTokens())));
                    var pricing = role.equals("generator") ? properties.generatorPricing() : properties.judgePricing();
                    if (pricing.inputUsdPerMillion() >= 0 && pricing.outputUsdPerMillion() >= 0) {
                        double cost = (usage.getPromptTokens() * pricing.inputUsdPerMillion()
                                + usage.getCompletionTokens() * pricing.outputUsdPerMillion()) / 1_000_000;
                        span.setAttribute("langfuse.observation.cost_details", JSON.writeValueAsString(Map.of("total", cost)));
                        span.setAttribute("lab.estimated_cost_usd", cost);
                    }
                }
            }
            return response;
        });
    }
    public List<SpanView> spans(String traceId) {
        return store.list("spans", SpanView.class).stream().filter(s -> s.traceId().equals(traceId))
                .sorted(Comparator.comparingLong(SpanView::startEpochNanos)).toList();
    }
    public Usage usage(String traceId) {
        var generations = spans(traceId).stream().filter(s -> s.attributes().containsKey("gen_ai.request.model")).toList();
        boolean tokensKnown = !generations.isEmpty() && generations.stream().allMatch(s -> s.attributes().containsKey("gen_ai.usage.input_tokens"));
        boolean costsKnown = !generations.isEmpty() && generations.stream().allMatch(s -> s.attributes().containsKey("lab.estimated_cost_usd"));
        return new Usage(tokensKnown ? sum(generations, "gen_ai.usage.input_tokens").longValue() : null,
                tokensKnown ? sum(generations, "gen_ai.usage.output_tokens").longValue() : null,
                costsKnown ? sum(generations, "lab.estimated_cost_usd") : null);
    }
    private Double sum(List<SpanView> spans, String key) {
        return spans.stream().map(s -> (Number)s.attributes().get(key)).mapToDouble(Number::doubleValue).sum();
    }
    public long exportFailures() { return exportFailures.sum(); }
    public void flush() { sdk.getSdkTracerProvider().forceFlush().join(10, java.util.concurrent.TimeUnit.SECONDS); }
    @PreDestroy public void close() { sdk.close(); }
}
