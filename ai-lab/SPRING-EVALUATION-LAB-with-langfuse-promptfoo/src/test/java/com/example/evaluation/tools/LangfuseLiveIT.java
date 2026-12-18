package com.example.evaluation.tools;

import org.junit.jupiter.api.*;
import tools.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.*;
import static com.example.evaluation.tools.ToolSupport.*;
import static org.assertj.core.api.Assertions.*;

/** Actual Ollama inference plus native Langfuse workers, with one Spring JVM at a time. */
class LangfuseLiveIT extends IntegrationSupport {
    JsonNode core,ids,dataset,item,production,completed;
    int baselinePrompt,candidatePrompt;
    @BeforeAll void setup() throws Exception {
        core=read(ROOT.resolve("reports/local-langfuse-e2e.json"));require(text(core,"result").equals("PASS"),"Run LangfuseCoreIT first");
        var prompts=list(core.path("checks")).stream().filter(c->text(c,"name").startsWith("Managed prompt")).findFirst().orElseThrow().path("evidence");
        baselinePrompt=prompts.path("baseline").asInt();candidatePrompt=prompts.path("candidate").asInt();
        start("ollama","local-langfuse-live-e2e.json");ids=new LangfuseBootstrap(lf).configure();
        dataset=api("/datasets/v1");item=dataset.path("dataset").path("items").path(0);api("/datasets/v1/sync",Map.of());
        report.put("costNote","Ollama token counts are measured; prices are teaching estimates, not invoices.");
    }
    @Test @Order(1) @DisplayName("Real local models installed with reproducible digests")
    void modelDigests() throws Exception {
        var response=request("http://127.0.0.1:11434/api/tags","GET",null,Map.of(),30);var models=new ArrayList<Object>();
        for(String name:List.of(text(config,"generatorModel"),text(config,"comparisonModel"))) {
            var found=list(response.path("models")).stream().filter(m->text(m,"name").equals(name)).findFirst().orElseThrow();
            assertThat(text(found,"digest")).hasSize(64);models.add(found);
        }
        artifacts.put("models",models);evidence(models);
    }
    @Test @Order(2) @DisplayName("Native custom model pricing for cost analytics")
    void modelPricing() throws Exception {
        var existing=new ArrayList<JsonNode>();
        for(int page=1;;page++) {
            var response=lf.api("/api/public/models?limit=100&page="+page);existing.addAll(list(response.path("data")));
            if(page>=response.path("meta").path("totalPages").asInt())break;
        }
        var pricing=new ArrayList<Object>();
        for(String name:List.of(text(config,"generatorModel"),text(config,"comparisonModel"))) {
            var model=existing.stream().filter(m->text(m,"modelName").equals(name) && !m.path("isLangfuseManaged").asBoolean()).findFirst().orElse(null);
            if(model==null)model=lf.api("POST","/api/public/models",Map.of("modelName",name,"matchPattern","^"+name.replace(".","[.]")+"$","unit","TOKENS",
                    "pricingTiers",List.of(Map.of("name","Teaching estimate (not provider billing)","isDefault",true,"priority",0,"conditions",List.of(),
                            "prices",Map.of("input",0.0000001,"output",0.0000002)))));
            assertThat(name).matches(text(model,"matchPattern"));pricing.add(Map.of("name",name,"id",text(model,"id")));
        }
        evidence(Map.of("models",pricing,"inputUsdPerMillion",0.10,"outputUsdPerMillion",0.20));
    }
    @Test @Order(3) @DisplayName("Live prompt comparison and model comparison on the same dataset case")
    void compareRealPromptsAndModels() throws Exception {
        var variants=List.of(Map.of("label","prompt-baseline","prompt",baselinePrompt,"model",text(config,"generatorModel")),
                Map.of("label","prompt-candidate","prompt",candidatePrompt,"model",text(config,"generatorModel")),
                Map.of("label","model-candidate","prompt",baselinePrompt,"model",text(config,"comparisonModel")));
        var results=new ArrayList<Object>();
        for(var variant:variants) {
            System.out.println("Actual inference: "+variant.get("label")+" / "+variant.get("model"));
            var result=api("/cases/"+text(item,"id"),Map.of("datasetVersion","v1","runId","live-"+UUID.randomUUID(),
                    "variant",Map.of("promptRef","langfuse:"+variant.get("prompt"),"model",variant.get("model"),"agentVersion","reply-v1")));
            assertThat(text(result,"error")).isEmpty();assertThat(text(result,"output")).isNotBlank();
            assertThat(result.path("usage").path("inputTokens").asLong()).isPositive();assertThat(result.path("usage").path("outputTokens").asLong()).isPositive();
            results.add(Map.of("variant",variant,"result",result));artifacts.put("modelComparisons",results);write();
        }
        evidence(results);
    }
    @Test @Order(4) @DisplayName("Production-style tracing and asynchronous online evaluation")
    void onlineEvaluation() throws Exception {
        production=api("/traffic",Map.of("task",item.path("task"),"variant",Map.of("promptRef","langfuse:production","model",text(config,"generatorModel"),"agentVersion","reply-v1")));
        assertThat(text(production,"draft")).isNotBlank();artifacts.put("productionTrace",production);write();
        completed=awaitSpring(app,text(production,"id"));artifacts.put("productionTrace",completed.path("trace"));
        assertThat(list(completed.path("spans"))).anyMatch(s->text(s,"name").equals("online-evaluation"));
        evidence(Map.of("traceId",text(production,"id"),"observationId",text(production,"observationId"),"decision",text(completed.path("trace").path("evaluation"),"decision")));
    }
    static JsonNode awaitSpring(SpringProcess app,String traceId) throws Exception {
        var view=poll("Spring asynchronous judges",()-> {
            var v=app.api("/traces/"+traceId);
            return Set.of("COMPLETED","ERROR","INTERRUPTED").contains(text(v.path("trace"),"evaluationStatus"))?v:null;
        },600,2000);
        assertThat(text(view.path("trace"),"evaluationStatus")).isEqualTo("COMPLETED");
        assertThat(view.path("trace").path("evaluation").path("checks").size()).isEqualTo(5);
        view.path("trace").path("evaluation").path("checks").properties().forEach(e->assertThat(text(e.getValue(),"status")).isIn("PASS","FAIL","SKIPPED"));
        return view;
    }
    static JsonNode awaitNative(LocalLangfuse lf,String trace) throws Exception {
        var data=poll("Native Langfuse worker scores",()-> {
            var rows=lf.api("/api/public/v3/scores?"+query(Map.of("traceId",trace,"source","EVAL","limit",100,"fields","details,subject,annotation"))).path("data");
            return list(rows).stream().anyMatch(s->text(s,"name").equals("managed.word_count"))
                    && list(rows).stream().anyMatch(s->text(s,"name").equals("Lab support LLM judge"))?rows:null;
        },600,2500);
        assertThat(list(data)).allMatch(s->text(s,"source").equals("EVAL"));
        assertThat(list(data)).anyMatch(s->text(s,"name").equals("managed.has_support_path"));return data;
    }
    @Test @Order(5) @DisplayName("Native Langfuse worker code evaluator and real LLM-as-a-judge scores")
    void managedWorkerScores() throws Exception {
        var values=awaitNative(lf,text(production,"id"));artifacts.put("nativeScores",values);
        evidence(Map.of("traceId",text(production,"id"),"codeEvaluatorId",text(ids,"codeEvaluatorId"),"judgeEvaluatorId",text(ids,"judgeEvaluatorId"),"scores",values));
    }
    @Test @Order(6) @DisplayName("Native human review queue with an explicit synthetic prefill")
    void reviewQueue() throws Exception {
        String queue=text(ids,"queueId");
        var queued=lf.api("POST","/api/public/annotation-queues/"+queue+"/items",Map.of("objectId",text(production,"observationId"),"objectType","OBSERVATION","status","PENDING"));
        var score=new LinkedHashMap<String,Object>(Map.of("id","prefill-"+UUID.randomUUID(),"traceId",text(production,"id"),"observationId",text(production,"observationId"),
                "queueId",queue,"source","ANNOTATION","configId",text(ids,"reviewConfigId"),"name","review.acceptable","value",0,
                "comment","SYNTHETIC JAVA E2E PREFILL. A person must inspect and replace this verdict; not expert gold."));
        score.put("metadata",Map.of("synthetic",true,"requiresHumanVerification",true));lf.api("POST","/api/public/scores",score);
        var items=lf.api("/api/public/annotation-queues/"+queue+"/items").path("data");
        assertThat(list(items)).anyMatch(i->text(i,"objectId").equals(text(production,"observationId")) && text(i,"status").equals("PENDING"));
        var result=Map.of("id",queue,"itemId",text(queued,"id"),"status","PENDING","actualHumanReviewPerformed",false);
        artifacts.put("reviewQueue",result);evidence(result);
    }
    @Test @Order(7) @DisplayName("Synthetic reviewed trace promoted into a new Langfuse dataset")
    void productionToDataset() throws Exception {
        String trace=text(production,"id");api("/traces/"+trace+"/annotations",Map.of("reviewer","synthetic-java-e2e-reviewer","acceptable",false,
                "correctedReply",text(item,"referenceReply"),"rationale","Synthetic integration exercise using the draft reference; no independent human judgment."));
        String version="production-java-"+System.currentTimeMillis();
        var promoted=api("/traces/"+trace+"/promote",Map.of("baseVersion","v1","newVersion",version,"itemId","production-reviewed-case","sanitizedTask",item.path("task")));
        var synced=api("/datasets/"+version+"/sync",Map.of());
        var remote=lf.api("/api/public/dataset-items/"+text(synced.path("itemIds"),"production-reviewed-case"));
        assertThat(text(remote,"sourceTraceId")).isEqualTo(trace);assertThat(promoted.path("dataset").path("items").size()).isEqualTo(4);
        assertThat(api("/datasets/v1").path("sha256")).isEqualTo(dataset.path("sha256"));
        evidence(Map.of("version",version,"datasetId",text(synced,"datasetId"),"sourceTraceId",trace,"sourceLabel","synthetic-java-e2e-reviewer","originalDatasetUnchanged",true));
    }
    @Test @Order(8) @DisplayName("Native Langfuse token, latency and modeled cost analytics")
    void metrics() throws Exception {
        var query=Map.of("view","observations","dimensions",List.of(Map.of("field","providedModelName")),
                "metrics",List.of(Map.of("measure","totalTokens","aggregation","sum"),Map.of("measure","latency","aggregation","avg"),Map.of("measure","totalCost","aggregation","sum"),Map.of("measure","count","aggregation","count")),
                "filters",List.of(Map.of("type","stringOptions","column","type","operator","any of","value",List.of("GENERATION"))),
                "fromTimestamp",report.get("startedAt"),"toTimestamp",Instant.now().plusSeconds(1).toString());
        var metrics=lf.api("/api/public/v2/metrics?"+ToolSupport.query(Map.of("query",com.example.evaluation.JsonSupport.JSON.writeValueAsString(query))));
        assertThat(list(metrics.path("data"))).anyMatch(r->r.path("sum_totalTokens").asDouble()>0);
        assertThat(list(metrics.path("data"))).anyMatch(r->r.path("sum_totalCost").asDouble()>0);
        var status=api("/status");assertThat(status.path("spanExportFailures").asLong()).isZero();assertThat(status.path("langfuse").path("failedRestRequests").asLong()).isZero();
        artifacts.put("metrics",metrics);evidence(metrics);
    }
}
