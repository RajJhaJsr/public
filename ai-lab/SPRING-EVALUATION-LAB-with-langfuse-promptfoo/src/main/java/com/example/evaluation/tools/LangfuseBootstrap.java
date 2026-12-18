package com.example.evaluation.tools;

import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.tools.ToolSupport.*;

/** Register native worker evaluators, rules and a review queue using Java HTTP calls. */
public final class LangfuseBootstrap {
    private final LocalLangfuse lf;
    public LangfuseBootstrap(LocalLangfuse lf) { this.lf=lf; }
    public JsonNode configure() throws Exception {
        var c=lf.init(); Path path=lf.local().resolve("langfuse-bootstrap.json");
        var ids=Files.exists(path) ? (tools.jackson.databind.node.ObjectNode)read(path) : JSON.createObjectNode();
        lf.api("PUT","/api/public/llm-connections",Map.of("provider","local-ollama","adapter","openai","secretKey","ollama",
                "baseURL","http://ollama:11434/v1","customModels",List.of(text(c,"generatorModel"),text(c,"comparisonModel")),
                "withDefaultModels",false,"config",Map.of("useResponsesApi",false)));
        ensure(ids,path,"codeEvaluatorId","/api/public/v2/evaluators",Map.of("name","Lab support code checks","type","code",
                "sourceCodeLanguage","TYPESCRIPT","description","Trusted local support/length checks; worker runtime requires JavaScript.",
                "sourceCode",Files.readString(ROOT.resolve("infra/langfuse/evaluators/support-checks.js"))));
        ensure(ids,path,"judgeEvaluatorId","/api/public/v2/evaluators",Map.of("name","Lab support LLM judge","type","llm_as_judge",
                "description","Real local inference; not calibrated against expert labels.","prompt",Files.readString(ROOT.resolve("infra/langfuse/evaluators/support-judge.txt")),
                "modelConfig",Map.of("provider","local-ollama","model",text(c,"judgeModel")),
                "variableMapping",List.of(Map.of("variable","input","source","input"),Map.of("variable","output","source","output")),
                "outputDefinition",Map.of("dataType","BOOLEAN","scoreValueInstructions","True means acceptable; false means a requirement was violated.",
                        "scoreReasoningInstructions","One short sentence grounded in the order facts and reply.")));
        var filter=List.of(Map.of("type","stringOptions","column","name","operator","any of","value",List.of("support-request")),
                Map.of("type","boolean","column","isRootObservation","operator","=","value",true));
        for (String type:List.of("code","judge")) ensure(ids,path,type+"RuleId","/api/public/v2/evaluation-rules",
                Map.of("name",type.equals("code")?"Lab online code checks":"Lab online LLM judge","enabled",true,"sampling",1,
                        "filter",filter,"evaluatorAssignments",List.of(Map.of("evaluatorId",text(ids,type+"EvaluatorId")))));
        ensure(ids,path,"reviewConfigId","/api/public/score-configs",Map.of("name","review.acceptable","dataType","BOOLEAN",
                "description","Human review; smoke prefills are explicitly synthetic."));
        ensure(ids,path,"queueId","/api/public/annotation-queues",Map.of("name","Support replies to review",
                "description","Inspect real traces; replace synthetic smoke prefills.","scoreConfigIds",List.of(text(ids,"reviewConfigId"))));
        System.out.println("Native code/LLM evaluators, live rules and review queue configured by Java.");
        return ids;
    }
    private void ensure(tools.jackson.databind.node.ObjectNode ids,Path file,String key,String endpoint,Object body) throws Exception {
        if (!text(ids,key).isBlank()) return;
        String id=text(lf.api("POST",endpoint,body),"id"); require(!id.isBlank(),"Missing evaluator/config ID"); ids.put(key,id); save(file,ids);
    }
}
