package com.example.evaluation.ops;

import com.example.evaluation.*;
import com.example.evaluation.Contracts.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.ops.OpsContracts.*;
import static org.assertj.core.api.Assertions.*;

class LangfuseContractTest {
    @TempDir Path directory;
    record Request(String path, String query, String auth, String ingestionVersion, String contentType, byte[] body) {}
    HttpServer server;
    final List<Request> requests = new CopyOnWriteArrayList<>();
    OpsProperties properties;
    ArtifactStore store;
    LangfuseGateway gateway;
    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String path = exchange.getRequestURI().getPath();
            requests.add(new Request(path, exchange.getRequestURI().getQuery(), exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestHeaders().getFirst("x-langfuse-ingestion-version"), exchange.getRequestHeaders().getFirst("Content-Type"), body));
            String response = "{}";
            if (path.contains("/prompts")) response = "{\"name\":\"order-support\",\"type\":\"text\",\"version\":7,\"prompt\":\"Managed prompt\"}";
            else if (path.endsWith("/datasets")) response = "{\"id\":\"remote-dataset\"}";
            else if (path.endsWith("/dataset-items")) response = JSON.writeValueAsString(Map.of("id", JSON.readTree(body).get("id").asString()));
            exchange.getResponseHeaders().add("Content-Type", path.contains("/otel/") ? "application/x-protobuf" : "application/json");
            byte[] bytes = path.contains("/otel/") ? new byte[0] : response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes); exchange.close();
        });
        server.start();
        properties = new OpsProperties(directory.toString(), "test-release", 1, 2,
                new OpsProperties.Langfuse(true, "http://127.0.0.1:" + server.getAddress().getPort(), "pk-test", "sk-test", "order-support", 60, false),
                new OpsProperties.Pricing(1, 2), new OpsProperties.Pricing(1, 2));
        store = new ArtifactStore(properties); gateway = new LangfuseGateway(properties, store);
    }
    @AfterEach void stop() { server.stop(0); }
    LabProperties lab(String mode) { return new LabProperties(mode, new LabProperties.ModelSettings("http://localhost:11434", "generator"),
            new LabProperties.ModelSettings("http://localhost:11434", "judge"), 1, 1); }

    @Test void promptPinningCachingAndDatasetProvenanceUseDocumentedRestShapes() throws Exception {
        var catalog = new PromptCatalog(gateway, properties);
        var pinned = catalog.resolve("langfuse:7", true);
        assertThat(pinned.version()).isEqualTo(7);
        catalog.resolve("langfuse:7", true);
        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).query()).isEqualTo("version=7");
        assertThat(requests.get(0).auth()).isEqualTo("Basic cGstdGVzdDpzay10ZXN0");
        assertThatThrownBy(() -> catalog.resolve("langfuse:production", true)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var dataset = new VersionedDatasets(store, new GoldenDataset()).get("v1");
        var link = gateway.sync(dataset);
        assertThat(link.datasetId()).isEqualTo("remote-dataset");
        assertThat(link.itemIds()).hasSize(3);
        assertThat(requests.stream().filter(r -> r.path().endsWith("/dataset-items"))).allSatisfy(r -> {
            var json = JSON.readTree(r.body());
            assertThat(json.get("input").has("order")).isTrue();
            assertThat(json.has("expectedOutput")).isTrue();
            assertThat(json.get("metadata").get("labelStatus").asString()).contains("DRAFT");
        });
        int before = requests.size(); gateway.sync(dataset); assertThat(requests).hasSize(before);
    }
    @Test void scoresNeverTurnErrorsOrSkippedChecksIntoZeroQuality() throws Exception {
        var check = Map.of("safety", new Check(Status.PASS, "safe", 1), "relevancy", new Check(Status.ERROR, "error", 1),
                "factualSupport", Check.skipped("not evaluated"));
        var report = new EvaluationReport("reply", Decision.REVIEW_REQUIRED, check, null, List.of(), null);
        var trace = new TraceRecord("a".repeat(32), "b".repeat(16), "2026-11-05T00:00:00Z", "DEMO_SCRIPTED", "experiment",
                new Variant("local:v1", null, "reply-v1"), null, new GoldenDataset().get("good").task(), "reply", "COMPLETED", report, null, 1);
        gateway.scores(trace);
        var bodies = requests.stream().map(r -> JSON.readTree(r.body())).toList();
        assertThat(bodies).hasSize(4); // 3 categorical statuses + only 1 boolean quality score
        assertThat(bodies.stream().filter(b -> b.get("dataType").asString().equals("BOOLEAN")))
                .singleElement().satisfies(b -> assertThat(b.get("name").asString()).isEqualTo("safety"));
        assertThat(bodies).allSatisfy(b -> assertThat(b.get("observationId").asString()).isEqualTo(trace.observationId()));
    }
    @Test void nativeOtlpExportKeepsRealUsageAndFiltersContentBeforeSending() {
        var telemetry = new LabTelemetry(store, properties, lab("ollama"), gateway);
        try {
            var prompt = new PromptCatalog(gateway, properties).resolve("local:v1", true);
            var variant = new Variant("local:v1", "generator", "reply-v1");
            var root = telemetry.root("experiment", "run-1", "baseline", "dataset-1", "case-1", variant, prompt);
            try (var ignored = telemetry.context(root, "experiment", "run-1", "baseline", "dataset-1", "case-1", variant, prompt).makeCurrent()) {
                telemetry.modelCall(p -> new ChatResponse(List.of(new Generation(new AssistantMessage("PRIVATE_REPLY"))),
                        ChatResponseMetadata.builder().usage(new DefaultUsage(10, 20)).build()),
                        new Prompt("PRIVATE_INPUT"), "generator", "generator", prompt);
            } finally { root.end(); }
            var usage = telemetry.usage(root.getSpanContext().getTraceId());
            assertThat(usage.inputTokens()).isEqualTo(10);
            assertThat(usage.outputTokens()).isEqualTo(20);
            assertThat(usage.estimatedCostUsd()).isCloseTo(0.00005, within(1e-10));
            telemetry.flush();
            var otlp = requests.stream().filter(r -> r.path().endsWith("/otel/v1/traces")).toList();
            assertThat(otlp).isNotEmpty().allSatisfy(r -> {
                assertThat(r.contentType()).contains("application/x-protobuf");
                assertThat(r.ingestionVersion()).isEqualTo("4");
                assertThat(r.auth()).startsWith("Basic ");
                String wire = new String(r.body(), StandardCharsets.ISO_8859_1);
                assertThat(wire).contains("langfuse.experiment.id").doesNotContain("PRIVATE_INPUT", "PRIVATE_REPLY");
            });
        } finally { telemetry.close(); }
    }
}
