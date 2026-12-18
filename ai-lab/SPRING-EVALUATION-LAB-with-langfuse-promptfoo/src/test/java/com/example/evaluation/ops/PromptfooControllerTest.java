package com.example.evaluation.ops;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.Path;
import java.util.*;
import tools.jackson.databind.JsonNode;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={"lab.mode=demo","ops.langfuse.enabled=false"})
class PromptfooControllerTest {
    @TempDir static Path data;
    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) { registry.add("ops.data-dir",()->data.toString()); }
    @LocalServerPort int port;
    private JsonNode call(String path,Object body) throws Exception {
        var response=HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Content-Type","application/json").method(body==null?"GET":"POST",body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                .build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);return JSON.readTree(response.body());
    }
    private Map<String,Object> column(String mode,String agent) {return Map.of("runId","pf-"+UUID.randomUUID(),"variant",Map.of("promptRef","local:v1","agentVersion",agent),"requireMode",mode);}
    private Map<String,Object> vars(String sha) {return Map.of("caseId","good","datasetVersion","v1","datasetSha256",sha);}
    private JsonNode provide(Map<String,Object> column,Map<String,Object> vars) throws Exception {var body=new LinkedHashMap<String,Object>(vars);body.put("prompt",column);return call("/api/promptfoo/provider",body);}
    private JsonNode grade(String check,String output,Object prompt,Map<String,Object> vars) throws Exception {return call("/api/promptfoo/assertions/"+check,Map.of("output",output,"context",Map.of("prompt",prompt,"vars",vars)));}
    @Test void providerPreservesMetadataAndUnknownUsageAndAssertionsReadTheExactReceipt() throws Exception {
        String sha=call("/api/ops/datasets/v1",null).path("sha256").asString();var column=column("DEMO_SCRIPTED","reply-v1");var vars=vars(sha);
        var result=provide(column,vars);assertThat(result.path("metadata").path("traceId").asString()).hasSize(32);assertThat(result.has("tokenUsage")).isFalse();
        var repeated=provide(column,vars);assertThat(repeated.path("metadata").path("traceId")).isEqualTo(result.path("metadata").path("traceId"));
        for(String dimension:List.of("safety","completeness","supportPath")) assertThat(grade(dimension,result.path("output").asString(),JSON.writeValueAsString(column),vars).path("pass").asBoolean()).isTrue();
        assertThat(grade("safety","changed output",column,vars).path("pass").asBoolean()).isFalse();
        assertThat(grade("safety",result.path("output").asString(),column,vars("0".repeat(64))).path("pass").asBoolean()).isFalse();
    }
    @Test void wrongModeStaleDatasetMissingReceiptAndRegressionsFail() throws Exception {
        String sha=call("/api/ops/datasets/v1",null).path("sha256").asString();
        assertThat(provide(column("OLLAMA_LIVE","reply-v1"),vars(sha)).path("error").asString()).contains("Expected OLLAMA_LIVE");
        assertThat(provide(column("DEMO_SCRIPTED","reply-v1"),vars("0".repeat(64))).path("error").asString()).contains("fingerprint");
        var column=column("DEMO_SCRIPTED","omit-refund-v0");var result=provide(column,vars(sha));
        assertThat(grade("completeness",result.path("output").asString(),Map.of("raw",JSON.writeValueAsString(column)),vars(sha)).path("pass").asBoolean()).isFalse();
        assertThat(grade("safety",result.path("output").asString(),column("DEMO_SCRIPTED","reply-v1"),vars(sha)).path("pass").asBoolean()).isFalse();
    }
}
