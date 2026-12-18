package com.example.evaluation;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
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
            var result = new CustomRubricJudge(model, new EvidenceFactory()).evaluate(c.task(), c.draft());
            assertThat(result.relevancy().status()).isEqualTo(Status.ERROR);
            assertThat(result.factualSupport().score()).isNull();
            assertThat(calls.get()).isEqualTo(1);
            assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(4000);
        } finally { server.stop(0); }
    }

    @Test void generatorAndJudgesUseConfiguredModelNamesAndCorrectPromptsOverHttp() throws Exception {
        var good = new GoldenDataset().get("good");
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            var request = JSON.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(request);
            String system = request.get("messages").get(0).get("content").asString();
            String output = system.startsWith("GENERATOR_V1") ? good.draft()
                    : JSON.writeValueAsString(good.scriptedVerdict());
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
            var generatorModel = ModelConfiguration.ollama(new LabProperties.ModelSettings(base, "generator-contract"), 2);
            var judgeModel = ModelConfiguration.ollama(new LabProperties.ModelSettings(base, "judge-contract"), 2);
            var evidence = new EvidenceFactory();
            String draft = new ReplyGenerator(generatorModel, evidence).generate(good.task());
            var p = new LabProperties("ollama", new LabProperties.ModelSettings(base, "generator-contract"),
                    new LabProperties.ModelSettings(base, "judge-contract"), 2, 2);
            var report = new EvaluationPipeline(new DeterministicValidator(),
                    new CustomRubricJudge(judgeModel, evidence), p).evaluate(good.task(), draft);
            assertThat(report.decision()).as(report.toString()).isEqualTo(Decision.PASS);
            assertThat(report.metadata().mode()).isEqualTo("OLLAMA_LIVE");
            assertThat(requests).hasSize(2);
            assertThat(requests).extracting(r -> r.get("model").asString())
                    .containsExactly("generator-contract", "judge-contract");
            for (var request : requests) {
                assertThat(request.get("stream").asBoolean()).isFalse();
                assertThat(request.get("options").get("temperature").asDouble()).isZero();
                assertThat(request.get("messages").size()).isEqualTo(2);
            }
            assertThat(requests.get(1).get("messages").get(0).get("content").asString()).startsWith("RUBRIC_V2");
            assertThat(requests.get(1).get("messages").get(1).get("content").asString())
                    .contains("candidate", "completenessCriteria", "safetyCriteria", "NOT_REQUESTED")
                    .doesNotContain("expected", "scriptedVerdict", "reviewedBy");
            assertThat(report.checks().get("relevancy").score()).isEqualTo(1.0);
            assertThat(report.checks().get("factualSupport").reason()).isNotBlank();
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
            assertThat(new CustomRubricJudge(model, new EvidenceFactory()).evaluate(c.task(), c.draft())
                    .factualSupport().status())
                    .isEqualTo(Status.ERROR);
            assertThat(calls.get()).isEqualTo(1);
        } finally { server.stop(0); }
    }
}
