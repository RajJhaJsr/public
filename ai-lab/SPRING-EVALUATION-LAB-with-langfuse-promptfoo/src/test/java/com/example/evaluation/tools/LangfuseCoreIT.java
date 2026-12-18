package com.example.evaluation.tools;

import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.tools.ToolSupport.*;
import static org.assertj.core.api.Assertions.*;

/** Real Docker Langfuse, predictable model fixtures. No Node or Python process is used. */
class LangfuseCoreIT extends IntegrationSupport {
    JsonNode dataset,link,baseline;
    int baselinePrompt,candidatePrompt;
    @BeforeAll void setup() throws Exception { start("demo","local-langfuse-e2e.json"); }
    @Test @Order(1) @DisplayName("Authenticated real Langfuse API")
    void authenticatedApi() throws Exception {
        assertThat(text(api("/status"),"mode")).isEqualTo("DEMO_SCRIPTED");
        assertThat(api("/status").path("langfuse").path("enabled").asBoolean()).isTrue();
        assertThat(list(lf.api("/api/public/projects").path("data"))).anyMatch(p->text(p,"id").equals(text(config,"projectId")));
        evidence(Map.of("projectId",text(config,"projectId"),"springMode","DEMO_SCRIPTED"));
    }
    @Test @Order(2) @DisplayName("Managed prompt versions, label promotion and rollback")
    void managedPrompts() throws Exception {
        var p1=api("/prompts/v1/publish",Map.of());var p2=api("/prompts/v2/publish",Map.of());
        baselinePrompt=p1.path("version").asInt();candidatePrompt=p2.path("version").asInt();assertThat(candidatePrompt).isGreaterThan(baselinePrompt);
        for(int version:new int[]{baselinePrompt,candidatePrompt,baselinePrompt}) {
            lf.api("PATCH","/api/public/v2/prompts/order-support/versions/"+version,Map.of("newLabels",List.of("production")));
            assertThat(lf.api("/api/public/v2/prompts/order-support?label=production").path("version").asInt()).isEqualTo(version);
        }
        assertThat(lf.api("/api/public/v2/prompts/order-support?version="+candidatePrompt).path("prompt")).isEqualTo(p2.path("prompt"));
        evidence(Map.of("baseline",baselinePrompt,"candidate",candidatePrompt,"production",baselinePrompt));
    }
    @Test @Order(3) @DisplayName("Golden dataset uploaded with reference answers and stable item IDs")
    void datasetSync() throws Exception {
        dataset=api("/datasets/v1");link=api("/datasets/v1/sync",Map.of());
        assertThat(link.path("itemIds").size()).isEqualTo(dataset.path("dataset").path("items").size());
        assertThat(api("/datasets/v1/sync",Map.of())).isEqualTo(link);
        var remote=lf.api("/api/public/dataset-items?"+query(Map.of("datasetName", "spring-evaluation-lab-v1-"+text(dataset,"sha256").substring(0,12),"limit",100)));
        assertThat(remote.path("data").size()).isEqualTo(3);assertThat(list(remote.path("data"))).allMatch(i->i.has("expectedOutput"));evidence(link);
    }
    @Test @Order(4) @DisplayName("Native Langfuse timestamp dataset versioning")
    void nativeDatasetHistory() throws Exception {
        String name="native-versioning-lesson",id="versioning-"+UUID.randomUUID();
        lf.api("POST","/api/public/v2/datasets",Map.of("name",name,"description","Historical snapshots by timestamp; Java integration exercise"));
        var body=new LinkedHashMap<String,Object>(Map.of("datasetName",name,"id",id,"input",Map.of("question","Where is my order?"),"expectedOutput","Original teaching reference"));
        var first=lf.api("POST","/api/public/dataset-items",body);body.put("expectedOutput","Revised teaching reference");
        var second=lf.api("POST","/api/public/dataset-items",body);assertThat(text(first,"version")).isNotBlank().isNotEqualTo(text(second,"version"));
        for(var version:List.of(first,second)) {
            var snapshot=lf.api("/api/public/dataset-items?"+query(Map.of("datasetName",name,"version",text(version,"version"),"limit",100)));
            assertThat(list(snapshot.path("data")).stream().filter(i->text(i,"id").equals(id)).findFirst().orElseThrow().path("expectedOutput")).isEqualTo(version.path("expectedOutput"));
        }
        evidence(Map.of("dataset",name,"itemId",id,"originalVersion",text(first,"version"),"revisedVersion",text(second,"version")));
    }
    private JsonNode runExperiment(String name,int version,String agent) throws Exception {
        return api("/experiments",Map.of("name",name,"datasetVersion","v1","variant",Map.of("promptRef","langfuse:"+version,"agentVersion",agent)));
    }
    @Test @Order(5) @DisplayName("Offline baseline with a numeric managed prompt version")
    void offlineBaseline() throws Exception {
        baseline=runExperiment("langfuse-baseline",baselinePrompt,"reply-v1");
        assertThat(list(baseline.path("cases"))).allMatch(c->text(c.path("evaluation"),"decision").equals("PASS"));artifacts.put("baseline",baseline);
        evidence(Map.of("id",text(baseline,"id"),"cases",baseline.path("cases").size(),"promptVersion",baselinePrompt));
    }
    @Test @Order(6) @DisplayName("Prompt and code comparison plus per-case quality regression gate")
    void qualityGateAndCodeRegression() throws Exception {
        var candidate=runExperiment("langfuse-prompt-code-candidate",candidatePrompt,"reply-v2");var broken=runExperiment("langfuse-broken-code",baselinePrompt,"omit-refund-v0");
        var goodGate=QualityGate.compare(baseline,candidate);var badGate=QualityGate.compare(baseline,broken);
        assertThat(goodGate.passed()).isTrue();assertThat(badGate.passed()).isFalse();assertThat(badGate.regressions()).isNotEmpty();
        var comparison=api("/compare?"+query(Map.of("baseline",text(baseline,"id"),"candidate",text(broken,"id"))));
        assertThat(comparison.path("passed").asBoolean()).isFalse();assertThat(comparison.toString()).contains("completeness");
        artifacts.putAll(Map.of("candidate",candidate,"broken",broken,"goodGate",goodGate,"regressionGate",badGate));
        for(var pair:Map.of("baseline",baseline,"candidate",candidate,"broken",broken).entrySet()) save(ROOT.resolve("reports/local-langfuse-"+pair.getKey()+".json"),pair.getValue());
        int pass=ToolSupport.run(cliCommand("quality-gate","reports/local-langfuse-baseline.json","reports/local-langfuse-candidate.json"),Map.of());
        int fail=ToolSupport.run(cliCommand("quality-gate","reports/local-langfuse-baseline.json","reports/local-langfuse-broken.json"),Map.of());
        assertThat(pass).isZero();assertThat(fail).isEqualTo(1);
        evidence(Map.of("baseline",text(baseline,"id"),"candidate",text(candidate,"id"),"broken",text(broken,"id"),"passingCandidateExit",pass,"intentionalRegressionExit",fail,"regressions",badGate.regressions()));
    }
    @Test @Order(7) @DisplayName("Native OTel hierarchy, prompt linkage and ingested evaluation scores")
    void nativeObservationsAndScores() throws Exception {
        String trace=text(baseline.path("cases").path(0),"traceId");
        var data=poll("OTel observations",()->{var rows=observations(trace).path("data");return rows.size()>=5?rows:null;},180,1500);
        var generation=list(data).stream().filter(o->text(o,"name").equals("generator.model")).findFirst().orElseThrow();
        assertThat(list(data)).anyMatch(o->!text(o,"parentObservationId").isBlank());assertThat(text(generation,"promptName")).isEqualTo("order-support");
        assertThat(generation.path("promptVersion").asInt()).isEqualTo(baselinePrompt);
        var values=poll("API scores",()->{var rows=scores(trace).path("data");return list(rows).stream().filter(s->text(s,"dataType").equals("BOOLEAN")).count()>=5?rows:null;},180,1500);
        assertThat(list(values)).allMatch(s->text(s,"source").equals("API"));evidence(Map.of("traceId",trace,"observations",data.size(),"scores",values,"promptVersion",baselinePrompt));
    }
    @Test @Order(8) @DisplayName("Native Langfuse experiments and dataset-linked experiment items")
    void nativeExperiments() throws Exception {
        var params=Map.of("fromStartTime",report.get("startedAt"),"limit",100);
        var experiments=poll("native experiments",()->{var rows=lf.api("/api/public/experiments?"+query(params)).path("data");return list(rows).stream().anyMatch(e->text(e,"id").equals(text(baseline,"id")))?rows:null;},180,1500);
        var items=lf.api("/api/public/experiment-items?"+query(Map.of("fromStartTime",report.get("startedAt"),"limit",100,"experimentId",text(baseline,"id"),"fields","core,dataset,io,metadata,scores"))).path("data");
        assertThat(items.size()).isEqualTo(3);var remoteIds=new HashSet<String>();link.path("itemIds").properties().forEach(e->remoteIds.add(e.getValue().asString()));
        assertThat(list(items)).allMatch(i->text(i,"experimentDatasetId").equals(text(link,"datasetId")) && remoteIds.contains(text(i,"experimentItemId")));
        artifacts.put("nativeExperiments",experiments);evidence(Map.of("experimentId",text(baseline,"id"),"datasetId",text(link,"datasetId"),"nativeItems",items.size()));
    }
}
