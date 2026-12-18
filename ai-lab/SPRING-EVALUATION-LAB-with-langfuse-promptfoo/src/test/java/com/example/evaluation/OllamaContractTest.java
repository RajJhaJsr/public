package com.example.evaluation;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import com.example.evaluation.ops.*;
import java.nio.file.Path;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import tools.jackson.databind.JsonNode;
import static com.example.evaluation.Contracts.*;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

/** Real Spring AI -> real HTTP transport -> stub Ollama protocol. No real LLM accuracy claim. */
class OllamaContractTest {
    @Test void slowProviderTimesOutAndReturnsErrorWithoutRetry() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/api/chat", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            try { Thread.sleep(1600); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            exchange.close();
        });
        server.start();
        try {
            var model = ModelConfiguration.ollama(new LabProperties.ModelSettings(
                    "http://127.0.0.1:" + server.getAddress().getPort(), "judge"), 1);
            var c = new GoldenDataset().get("good");
            long start = System.nanoTime();
            var result = new BuiltInChecks(model, new EvidenceFactory()).relevancy(c.task(), c.draft());
            assertThat(result.status()).isEqualTo(Status.ERROR);
            assertThat(calls.get()).isEqualTo(1);
            assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(4000);
        } finally { server.stop(0); }
    }

    @Test void generatorAndJudgesUseConfiguredModelNamesAndCorrectPromptsOverHttp(@TempDir Path directory) throws Exception {
        var good = new GoldenDataset().get("good");
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            var request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(request);
            String system = request.get("messages").get(0).get("content").asString();
            String output = system.startsWith("GENERATOR_V1") ? good.draft()
                    : system.startsWith("RUBRIC_V1") ? JSON.writeValueAsString(good.scriptedVerdict()) : "YES";
            String response = JSON.writeValueAsString(Map.of(
                    "model", request.get("model").asString(), "created_at", "2026-10-29T00:00:00Z",
                    "message", Map.of("role", "assistant", "content", output), "done", true,
                    "done_reason", "stop", "prompt_eval_count", 50, "eval_count", 20));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var body = exchange.getResponseBody()) { body.write(bytes); }
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var generatorModel = ModelConfiguration.ollama(new LabProperties.ModelSettings(base, "generator-contract"), 2, 320);
            var evidence = new EvidenceFactory();
            String draft = new ReplyGenerator(generatorModel, evidence).generate(good.task());
            var p = new LabProperties("ollama", new LabProperties.ModelSettings(base, "generator-contract"),
                    new LabProperties.ModelSettings(base, "judge-contract"), 2, 2);
            var ops = new OpsProperties(directory.toString(), "contract", 1, 1,
                    new OpsProperties.Langfuse(false, "http://localhost:3000", "", "", "order-support", 60, false),
                    new OpsProperties.Pricing(-1,-1), new OpsProperties.Pricing(-1,-1));
            var store = new ArtifactStore(ops);
            var telemetry = new LabTelemetry(store, ops, p, new LangfuseGateway(ops, store));
            EvaluationReport report;
            try {
                // Exercise the production bean's telemetry decorator, not just the raw model.
                var judgeModel = new ModelConfiguration().judgeModel(p, new GoldenDataset(), telemetry);
                var pipeline = new EvaluationPipeline(new DeterministicValidator(), new BuiltInChecks(judgeModel, evidence),
                        new CustomRubricJudge(judgeModel, evidence), p);
                report = telemetry.step("request", "chain", () -> pipeline.evaluate(good.task(), draft));
            } finally { telemetry.close(); }
            assertThat(report.decision()).as(report.toString()).isEqualTo(Decision.PASS);
            assertThat(report.metadata().mode()).isEqualTo("OLLAMA_LIVE");
            assertThat(requests).hasSize(4);
            assertThat(requests).extracting(r -> r.get("model").asString())
                    .containsExactly("generator-contract", "judge-contract", "judge-contract", "judge-contract");
            for (var request : requests) {
                assertThat(request.get("stream").asBoolean()).isFalse();
                assertThat(request.get("options").get("temperature").asDouble()).isZero();
                assertThat(request.get("messages").size()).isEqualTo(2);
            }
            assertThat(requests.get(3).get("messages").get(1).get("content").asString())
                    .doesNotContain("expected", "scriptedVerdict", "reviewedBy");
            assertThat(requests.get(0).get("options").get("num_predict").asInt()).isEqualTo(320);
            var format = requests.get(3).get("format");
            assertThat(format.get("type").asString()).isEqualTo("object");
            assertThat(format.get("properties").get("completeness").get("minItems").asInt()).isGreaterThan(0);
        } finally { server.stop(0); }
    }

    @Test void providerFailureIsBoundedAndNotRetriedOrPassed() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            calls.incrementAndGet();
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.start();
        try {
            var model = ModelConfiguration.ollama(new LabProperties.ModelSettings(
                    "http://127.0.0.1:" + server.getAddress().getPort(), "judge"), 1);
            var c = new GoldenDataset().get("good");
            assertThat(new BuiltInChecks(model, new EvidenceFactory()).factualSupport(c.task(), c.draft()).status())
                    .isEqualTo(Status.ERROR);
            assertThat(calls.get()).isEqualTo(1);
        } finally { server.stop(0); }
    }
}
