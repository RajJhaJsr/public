package com.example.evaluation.ops;

import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.ops.OpsContracts.*;

/** Public REST APIs for prompts, datasets and scores. Traces use native OTel separately. */
@Component
public class LangfuseGateway {
    private final OpsProperties.Langfuse config;
    private final ArtifactStore store;
    // Next.js behind Docker Desktop's local proxy serves HTTP/1.1. Avoid h2c upgrade
    // requests, which can close a Java HttpClient connection before response headers.
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private final LongAdder writes = new LongAdder(), failures = new LongAdder();
    private volatile String lastFailure = "NONE";
    public LangfuseGateway(OpsProperties p, ArtifactStore store) {
        this.config = p.langfuse(); this.store = store;
        if (config.enabled() && (config.publicKey() == null || config.publicKey().isBlank()
                || config.secretKey() == null || config.secretKey().isBlank()))
            throw new IllegalArgumentException("LANGFUSE_ENABLED requires public and secret keys");
    }
    public String auth() {
        return "Basic " + Base64.getEncoder().encodeToString((config.publicKey() + ":" + config.secretKey()).getBytes(StandardCharsets.UTF_8));
    }
    public String baseUrl() { return config.baseUrl().replaceAll("/+$", ""); }
    public boolean enabled() { return config.enabled(); }
    public Map<String, Object> status() {
        return Map.of("enabled", enabled(), "contentExportEnabled", config.captureContent(),
                "successfulRestRequests", writes.sum(), "failedRestRequests", failures.sum(), "lastRestFailure", lastFailure);
    }
    private JsonNode request(String method, String path, Object body) {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Enable and configure Langfuse first");
        try {
            var builder = HttpRequest.newBuilder(URI.create(baseUrl() + path)).timeout(Duration.ofSeconds(30))
                    .header("Authorization", auth()).header("Content-Type", "application/json");
            var response = http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                lastFailure = "HTTP_" + response.statusCode();
                throw new IllegalStateException(lastFailure);
            }
            writes.increment();
            return response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body());
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            failures.increment();
            if (!(e instanceof IllegalStateException)) lastFailure = e.getClass().getSimpleName();
            // Never include response bodies, authorization headers or customer data in errors.
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Langfuse API request failed");
        }
    }
    public JsonNode getPrompt(String selector) {
        String query = selector.equals("production") ? "label=production" : "version=" + selector;
        return request("GET", "/api/public/v2/prompts/" + encode(config.promptName()) + "?" + query, null);
    }
    public JsonNode publishPrompt(PromptSnapshot prompt) {
        return request("POST", "/api/public/v2/prompts", Map.of("name", config.promptName(), "type", "text",
                "prompt", prompt.text(), "labels", List.of("staging"), "config", Map.of("localSha256", prompt.sha256())));
    }
    public DatasetLink sync(DatasetView view) {
        var d = view.dataset();
        if (store.exists("dataset-links", d.version())) {
            var link = store.read("dataset-links", d.version(), DatasetLink.class);
            if (!link.sha256().equals(view.sha256()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Dataset content changed after sync");
            return link;
        }
        String name = "spring-evaluation-lab-" + d.version() + "-" + view.sha256().substring(0, 12);
        var remote = request("POST", "/api/public/v2/datasets", Map.of("name", name,
                "description", d.description(), "metadata", Map.of("sha256", view.sha256(), "version", d.version())));
        var itemIds = new LinkedHashMap<String, String>();
        for (var item : d.items()) {
            var body = new LinkedHashMap<String, Object>();
            body.put("datasetName", name);
            body.put("id", ArtifactStore.hash(List.of(name, item.id())));
            body.put("input", item.task()); body.put("expectedOutput", item.referenceReply());
            body.put("metadata", Map.of("localCaseId", item.id(), "labelStatus", item.labelStatus(), "tags", item.tags()));
            if (item.sourceTraceId() != null) body.put("sourceTraceId", item.sourceTraceId());
            var response = request("POST", "/api/public/dataset-items", body);
            itemIds.put(item.id(), response.get("id").asString());
        }
        var link = new DatasetLink(remote.get("id").asString(), Map.copyOf(itemIds), view.sha256());
        store.create("dataset-links", d.version(), link);
        return link;
    }
    /** Idempotent score IDs allow an explicit retry; ERROR/SKIPPED are categorical, not zero quality. */
    public void scores(TraceRecord trace) {
        if (!enabled() || trace.evaluation() == null) return;
        trace.evaluation().checks().forEach((dimension, check) -> {
            String status = check.status().name();
            score(trace, dimension + ".status", status, "CATEGORICAL", Map.of("evaluator", "spring-evaluation-v1"));
            if (status.equals("PASS") || status.equals("FAIL"))
                score(trace, dimension, status.equals("PASS") ? 1 : 0, "BOOLEAN", Map.of("evaluator", "spring-evaluation-v1"));
        });
    }
    public void humanScore(TraceRecord trace, Annotation annotation) {
        if (enabled()) score(trace, "human.acceptable", annotation.acceptable() ? 1 : 0, "BOOLEAN",
                Map.of("reviewer", annotation.reviewer(), "annotationId", annotation.id(), "origin", "local-human-review"));
    }
    private void score(TraceRecord trace, String name, Object value, String type, Map<String, String> metadata) {
        try {
            request("POST", "/api/public/scores", Map.of("id", ArtifactStore.hash(List.of(trace.id(), name)),
                    "traceId", trace.id(), "observationId", trace.observationId(), "name", name,
                    "dataType", type, "value", value, "environment", trace.environment(), "metadata", metadata,
                    "timestamp", trace.createdAt()));
        } catch (ResponseStatusException ignored) { /* Evaluation results stay durable locally; /status shows failures. */ }
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }
}
