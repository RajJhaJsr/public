package com.example.evaluation.ops;

import com.example.evaluation.GoldenDataset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"lab.mode=demo", "ops.langfuse.enabled=false", "ops.online-sample-rate=1"})
class OperationsHttpTest {
    @TempDir static Path data;
    @DynamicPropertySource static void storage(DynamicPropertyRegistry r) { r.add("ops.data-dir", () -> data.toString()); }
    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    HttpResponse<String> call(String method, String path, Object body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ops" + path))
                .header("Content-Type", "application/json").method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
    }
    tools.jackson.databind.JsonNode ok(String method, String path, Object body) throws Exception {
        var response = call(method, path, body);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }
    Map<String, Object> run(String name, String dataset, String code) {
        return Map.of("name", name, "datasetVersion", dataset, "variant", Map.of("promptRef", "local:v1", "agentVersion", code));
    }
    @Test void actualCodeRegressionIsVisibleInCasesSpansAndComparison() throws Exception {
        var baseline = ok("POST", "/experiments", run("baseline", "v1", "reply-v1"));
        var candidate = ok("POST", "/experiments", run("broken", "v1", "omit-refund-v0"));
        assertThat(baseline.get("cases").size()).isEqualTo(3);
        assertThat(baseline.get("variant").get("model").asString()).isEqualTo("scripted-generator");
        assertThat(baseline.get("codeFingerprint").asString()).hasSize(64);
        var secondPrompt = ok("POST", "/experiments", Map.of("name", "prompt-v2", "datasetVersion", "v1",
                "variant", Map.of("promptRef", "local:v2", "agentVersion", "reply-v1")));
        assertThat(secondPrompt.get("cases").get(0).get("evaluation").get("metadata").get("generatorPrompt").asString())
                .contains("local:v2", "order-support@2", secondPrompt.get("prompt").get("sha256").asString());
        assertThat(candidate.get("cases").get(1).get("evaluation").get("decision").asString()).isEqualTo("PASS");
        var diff = ok("GET", "/compare?baseline=" + baseline.get("id").asString() + "&candidate=" + candidate.get("id").asString(), null);
        assertThat(diff.get("passed").asBoolean()).isFalse();
        assertThat(diff.toString()).contains("Per-case regression", "completeness", "good");
        String traceId = candidate.get("cases").get(0).get("traceId").asString();
        var trace = ok("GET", "/traces/" + traceId, null);
        assertThat(trace.get("spans").size()).isEqualTo(7); // root + generator + code + evaluation + 3 judge calls
        for (var span : trace.get("spans")) {
            assertThat(span.get("traceId").asString()).isEqualTo(traceId);
            assertThat(span.get("attributes").get("langfuse.experiment.id").asString()).isEqualTo(candidate.get("id").asString());
        }
        assertThat(candidate.get("cases").get(0).get("usage").get("inputTokens").isNull()).isTrue();
    }
    @Test void datasetAndEvaluatorIdentityMatterAndInputsAreValidated() throws Exception {
        var a = ok("POST", "/experiments", run("a", "v1", "reply-v1"));
        var b = ok("POST", "/experiments", run("b", "v2", "reply-v1"));
        var diff = ok("GET", "/compare?baseline=" + a.get("id").asString() + "&candidate=" + b.get("id").asString(), null);
        assertThat(diff.get("passed").asBoolean()).isFalse();
        assertThat(diff.toString()).contains("Dataset fingerprints differ", "unmatched");
        assertThat(call("POST", "/experiments", Map.of("name", "bad", "datasetVersion", "../outside", "variant", Map.of())).statusCode()).isEqualTo(400);
        assertThat(call("POST", "/experiments", Map.of("name", "mutable", "datasetVersion", "v1", "variant", Map.of("promptRef", "langfuse:production"))).statusCode()).isEqualTo(400);
        assertThat(call("POST", "/datasets/v1/sync", Map.of()).statusCode()).isEqualTo(409);
    }
    @Test void onlineEvaluationHumanReviewAndImmutablePromotionFormAFeedbackLoop() throws Exception {
        var task = new GoldenDataset().get("good").task();
        String originalHash = ok("GET", "/datasets/v1", null).get("sha256").asString();
        var queued = ok("POST", "/traffic", Map.of("task", task, "variant", Map.of("agentVersion", "omit-refund-v0")));
        assertThat(queued.get("evaluationStatus").asString()).isEqualTo("QUEUED");
        String id = queued.get("id").asString();
        tools.jackson.databind.JsonNode view = null;
        for (int attempt = 0; attempt < 100; attempt++) {
            view = ok("GET", "/traces/" + id, null);
            if (view.get("trace").get("evaluationStatus").asString().equals("COMPLETED")) break;
            Thread.sleep(25);
        }
        assertThat(view.get("trace").get("evaluation").get("decision").asString()).isEqualTo("FAIL");
        String version = "review-" + UUID.randomUUID();
        var promote = Map.of("baseVersion", "v1", "newVersion", version, "itemId", "reviewed", "sanitizedTask", task);
        assertThat(call("POST", "/traces/" + id + "/promote", promote).statusCode()).isEqualTo(409);
        ok("POST", "/traces/" + id + "/annotations", Map.of("reviewer", "test-reviewer", "acceptable", false,
                "rationale", "Missing refund status"));
        assertThat(call("POST", "/traces/" + id + "/promote", promote).statusCode()).isEqualTo(409);
        ok("POST", "/traces/" + id + "/annotations", Map.of("reviewer", "test-reviewer", "acceptable", false,
                "rationale", "Reference corrected using supplied facts", "correctedReply", new GoldenDataset().get("good").draft()));
        var snapshot = ok("POST", "/traces/" + id + "/promote", promote);
        assertThat(snapshot.get("dataset").get("items").size()).isEqualTo(4);
        assertThat(snapshot.get("dataset").get("items").get(3).get("sourceTraceId").asString()).isEqualTo(id);
        assertThat(call("POST", "/traces/" + id + "/promote", promote).statusCode()).isEqualTo(409);
        assertThat(ok("GET", "/datasets/v1", null).get("sha256").asString()).isEqualTo(originalHash);
        assertThat(ok("GET", "/analytics", null).toString()).contains("callsWithTokenUsage", "scripted-judge", "COMPLETED");
    }
}
