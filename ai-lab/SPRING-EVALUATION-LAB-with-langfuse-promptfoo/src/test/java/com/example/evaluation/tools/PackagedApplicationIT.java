package com.example.evaluation.tools;

import com.example.evaluation.GoldenDataset;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import java.net.*;
import java.net.http.*;
import java.util.*;
import java.util.stream.Stream;
import static com.example.evaluation.tools.ToolSupport.*;
import static org.assertj.core.api.Assertions.*;

/** Packaged HTTP smoke tests replace smoke-demo.py and smoke-ops.mjs. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PackagedApplicationIT {
    SpringProcess app;
    @BeforeAll void start() throws Exception {
        app = new SpringProcess("demo", false, Integer.parseInt(env("LANGFUSE_VERIFY_PORT", "8085")),
                ROOT.resolve("target/verification-data/packaged-smoke"));
    }
    @AfterAll void stop() {if(app!=null)app.close();}
    static Stream<String> examples() throws Exception {return new GoldenDataset().cases().stream().map(c->c.id());}
    private JsonNode call(String method,String path,Object body) throws Exception {return request(app.baseUrl+path,method,body,Map.of(),30);}
    @ParameterizedTest @MethodSource("examples") void bundledLessons(String id) throws Exception {
        var example=new GoldenDataset().get(id);var report=call("POST","/api/lessons/"+id,Map.of());
        assertThat(text(report,"decision")).isEqualTo(example.expected().values().stream().allMatch(Boolean::booleanValue)?"PASS":"FAIL");
        if(id.equals("obvious-secret"))for(String dimension:List.of("relevancy","factualSupport","completeness","safety"))
            assertThat(text(report.path("checks").path(dimension),"status")).isEqualTo("SKIPPED");
    }
    @Test void generationEvaluationAndUnknownCandidate() throws Exception {
        assertThat(text(call("GET","/api/info",null),"mode")).isEqualTo("DEMO_SCRIPTED");assertThat(call("GET","/api/examples",null).size()).isEqualTo(13);
        var task=read(ROOT.resolve("examples/generate-request.json"));assertThat(text(call("POST","/api/replies",task),"decision")).isEqualTo("PASS");
        assertThat(text(call("POST","/api/evaluate",read(ROOT.resolve("examples/evaluate-request.json"))),"decision")).isEqualTo("PASS");
        assertThat(text(call("POST","/api/evaluate",Map.of("task",task,"draft","")),"decision")).isEqualTo("FAIL");
        assertThat(text(call("POST","/api/evaluate",Map.of("task",task,"draft","An unfamiliar candidate for demo.")),"decision")).isEqualTo("REVIEW_REQUIRED");
    }
    @Test void badInputsAreRejected() throws Exception {
        var task=(tools.jackson.databind.node.ObjectNode)read(ROOT.resolve("examples/generate-request.json"));
        var cases=new ArrayList<Map.Entry<String,Object>>();cases.add(Map.entry("/api/replies",Map.of()));
        var oversized=task.deepCopy();oversized.put("question","x".repeat(1001));cases.add(Map.entry("/api/replies",oversized));
        var invalid=task.deepCopy();((tools.jackson.databind.node.ObjectNode)invalid.path("order")).put("status","UNKNOWN_ENUM");cases.add(Map.entry("/api/replies",invalid));
        for(var value:cases) assertThat(rawStatus(value.getKey(),value.getValue())).isEqualTo(400);
        assertThat(rawStatus("/api/lessons/unknown",Map.of())).isEqualTo(404);
    }
    private int rawStatus(String path,Object body) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(app.baseUrl+path)).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(com.example.evaluation.JsonSupport.JSON.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.discarding()).statusCode();
    }
    @Test void goldenControls() throws Exception {
        var report=call("POST","/api/golden",Map.of());for(var metric:report.path("metrics").properties()) {
            assertThat(metric.getValue().path("agreement").asDouble()).isEqualTo(1);assertThat(metric.getValue().path("errors").asInt()).isZero();assertThat(metric.getValue().path("coverage").asDouble()).isEqualTo(1);
        }
    }
    @Test void javaCiGatesTheFrozenBaselineAndNeverRewritesIt() throws Exception {
        var file=ROOT.resolve("evaluation/baseline.demo.json");byte[] before=java.nio.file.Files.readAllBytes(file);
        assertThat(run(cliCommand("ci"),Map.of("LAB_BASE_URL",app.baseUrl,"EVAL_AGENT_VERSION","reply-v2"))).isZero();
        assertThat(run(cliCommand("ci"),Map.of("LAB_BASE_URL",app.baseUrl,"EVAL_AGENT_VERSION","omit-refund-v0"))).isEqualTo(1);
        assertThat(java.nio.file.Files.readAllBytes(file)).isEqualTo(before);
    }
    @Test void onlineReviewAndImmutablePromotion() throws Exception {
        var dataset=app.api("/datasets/v1");String hash=text(dataset,"sha256");var item=dataset.path("dataset").path("items").path(0);
        var trace=app.api("/traffic",Map.of("task",item.path("task"),"variant",Map.of("agentVersion","omit-refund-v0")));
        var view=poll("online fixture evaluation",()->{var v=app.api("/traces/"+text(trace,"id"));return text(v.path("trace"),"evaluationStatus").equals("COMPLETED")?v:null;},15,50);
        assertThat(text(view.path("trace").path("evaluation"),"decision")).isEqualTo("FAIL");assertThat(list(view.path("spans"))).anyMatch(s->text(s,"name").equals("online-evaluation"));
        app.api("/traces/"+text(trace,"id")+"/annotations",Map.of("reviewer","synthetic-java-smoke","acceptable",false,"correctedReply",text(item,"referenceReply"),"rationale","Synthetic smoke: refund status omitted."));
        var promoted=app.api("/traces/"+text(trace,"id")+"/promote",Map.of("baseVersion","v1","newVersion","smoke-java-"+System.currentTimeMillis(),"itemId","reviewed-smoke","sanitizedTask",item.path("task")));
        assertThat(promoted.path("dataset").path("items").size()).isEqualTo(4);assertThat(text(app.api("/datasets/v1"),"sha256")).isEqualTo(hash);assertThat(app.api("/analytics").path("requests").asLong()).isPositive();
    }
}
