package com.example.tutorial;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Exports one OpenTelemetry generation per answer to the configured Langfuse project. */
@Component
public class LangfuseTracing {
    private final JsonMapper json;
    private final SdkTracerProvider provider;
    private final Tracer tracer;

    public LangfuseTracing(JsonMapper json,
            @Value("${tutorial.langfuse.base-url}") String baseUrl,
            @Value("${tutorial.langfuse.public-key}") String publicKey,
            @Value("${tutorial.langfuse.secret-key}") String secretKey) {
        if (publicKey.isBlank() || secretKey.isBlank()) {
            throw new IllegalStateException("Run .\\langfuse.cmd in the tutorial folder or set LANGFUSE_BASE_URL, LANGFUSE_PUBLIC_KEY and LANGFUSE_SECRET_KEY.");
        }
        this.json = json;
        String credentials = Base64.getEncoder().encodeToString(
                (publicKey + ":" + secretKey).getBytes(StandardCharsets.UTF_8));
        var exporter = OtlpHttpSpanExporter.builder()
                .setEndpoint(baseUrl.replaceFirst("/+$", "") + "/api/public/otel/v1/traces")
                .addHeader("Authorization", "Basic " + credentials)
                .addHeader("x-langfuse-ingestion-version", "4")
                .setTimeout(Duration.ofSeconds(5))
                .build();
        this.provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter))
                .build();
        this.tracer = provider.get("langfuse-promptfoo-tutorial");
    }

    public Span startGeneration(String prompt, String question) {
        return tracer.spanBuilder("tutorial-answer")
                .setNoParent()
                .setAttribute("langfuse.environment", "beginner-tutorial")
                .setAttribute("langfuse.observation.type", "generation")
                .setAttribute("gen_ai.request.model", "tutorial-stub")
                .setAttribute("langfuse.observation.input", json.writeValueAsString(
                        Map.of("systemPrompt", prompt, "question", question)))
                .startSpan();
    }

    @PreDestroy
    public void close() {
        provider.close();
    }
}
