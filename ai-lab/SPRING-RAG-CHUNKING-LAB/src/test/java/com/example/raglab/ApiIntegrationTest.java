package com.example.raglab;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import java.net.URI;
import java.net.http.*;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

/** Real Spring Boot HTTP server, real parser/corpus/retrieval, no external model. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiIntegrationTest {
    @Value("${local.server.port}") private int port;
    private final HttpClient client=HttpClient.newHttpClient();
    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).GET().build(),HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> post(String path,String json) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void startsWithoutOllamaAndReportsTheActualBackend() throws Exception {
        var r=get("/api/status"); assertThat(r.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(r.body(),"$.searchMethod")).isEqualTo("KEYWORD_OVERLAP_DEMO");
        assertThat(JsonPath.<Boolean>read(r.body(),"$.generationEnabled")).isFalse();
        assertThat(JsonPath.<Integer>read(r.body(),"$.documents")).isEqualTo(3);
    }
    @Test void comparesBothModesThroughHttp() throws Exception {
        var r=post("/api/compare","{\"query\":\"client callback verification\",\"topK\":1}");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<String>read(r.body(),"$.structural.context")).doesNotContain("prohibits release");
        assertThat(JsonPath.<String>read(r.body(),"$.parentChild.context")).contains("prohibits release");
    }
    @Test void letsLearnerInspectOriginalSourcesAndChunks() throws Exception {
        assertThat(get("/api/documents").body()).contains("Wholesale Wire Review Manual");
        var r=get("/api/children?documentId=wire-review"); assertThat(r.statusCode()).isEqualTo(200);
        assertThat(JsonPath.<List<String>>read(r.body(),"$[*].documentId")).allMatch("wire-review"::equals);
    }
    @Test void refusesToPretendGenerationExistsInDemoMode() throws Exception {
        var r=post("/api/ask","{\"query\":\"callback\"}");
        assertThat(r.statusCode()).isEqualTo(503); assertThat(r.body()).contains("GENERATION_DISABLED");
    }
    @Test void validatesQueryLimitsAndMode() throws Exception {
        assertThat(post("/api/retrieve","{\"query\":\" \"}").statusCode()).isEqualTo(400);
        assertThat(post("/api/retrieve","{\"query\":\"callback\",\"topK\":0}").statusCode()).isEqualTo(400);
        assertThat(post("/api/retrieve","{\"query\":\"callback\",\"mode\":\"UNKNOWN\"}").statusCode()).isEqualTo(400);
        assertThat(post("/api/retrieve","not-json").statusCode()).isEqualTo(400);
    }
    @Test void reportsNoEvidenceWithoutFabricatingAnAnswer() throws Exception {
        var r=post("/api/retrieve","{\"query\":\"photosynthesis chlorophyll\"}");
        assertThat(r.statusCode()).isEqualTo(200); assertThat(JsonPath.<List<?>>read(r.body(),"$.evidence")).isEmpty();
    }
}
