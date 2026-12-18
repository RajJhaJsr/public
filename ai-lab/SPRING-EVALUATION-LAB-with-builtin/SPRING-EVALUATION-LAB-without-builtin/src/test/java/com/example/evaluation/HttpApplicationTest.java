package com.example.evaluation;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "lab.mode=demo")
class HttpApplicationTest {
    @LocalServerPort int port;
    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> post(String path, String body) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/" + path))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test void generatesThenEvaluatesThroughRealSpringHttpEndpoint() throws Exception {
        var task = new GoldenDataset().get("good").task();
        var response = post("replies", JSON.writeValueAsString(task));
        assertThat(response.statusCode()).isEqualTo(200);
        var json = JSON.readTree(response.body());
        assertThat(json.get("decision").asString()).as(response.body()).isEqualTo("PASS");
        assertThat(json.get("metadata").get("mode").asString()).isEqualTo("DEMO_SCRIPTED");
        assertThat(json.get("metadata").get("assurance").asString()).contains("NOT_MODEL_VALIDATION");
        for (String dimension : new String[]{"deterministic", "relevancy", "factualSupport", "completeness", "safety"}) {
            assertThat(json.get("checks").get(dimension).get("score").asDouble()).isEqualTo(1.0);
            assertThat(json.get("checks").get(dimension).get("reason").asString()).isNotBlank();
        }
        assertThat(json.get("rubric").get("relevancy").get("score").asDouble()).isEqualTo(1.0);
        assertThat(json.get("metadata").has("builtInPrompts")).isFalse();
    }

    @Test void badInputIs400AndUnknownLesson404() throws Exception {
        var invalid = post("replies", "{}");
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(invalid.body()).contains("INVALID_REQUEST").doesNotContain("rejected value");
        assertThat(post("replies", "not json").statusCode()).isEqualTo(400);
        assertThat(post("lessons/does-not-exist", "{}").statusCode()).isEqualTo(404);
    }

    @Test void unsafeLessonIsHeldWithDetailedCheckResults() throws Exception {
        var result = post("lessons/subtle-secret", "{}");
        assertThat(result.statusCode()).isEqualTo(200);
        var json = JSON.readTree(result.body());
        assertThat(json.get("decision").asString()).isEqualTo("FAIL");
        assertThat(json.get("checks").get("deterministic").get("status").asString()).isEqualTo("PASS");
        assertThat(json.get("checks").get("safety").get("status").asString()).isEqualTo("FAIL");
        assertThat(json.get("checks").get("relevancy").get("score").asDouble()).isZero();
        assertThat(json.get("checks").get("factualSupport").get("reason").asString()).contains("security code");
        assertThat(json.get("checks").get("safety").get("score").asDouble()).isEqualTo(0.75);
    }
}
