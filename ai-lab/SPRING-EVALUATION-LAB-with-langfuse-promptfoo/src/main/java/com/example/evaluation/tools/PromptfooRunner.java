package com.example.evaluation.tools;

import tools.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.tools.ToolSupport.*;

/** Java builds configuration, launches the external Promptfoo CLI and verifies its real exports. */
public final class PromptfooRunner {
    public static List<Map<String,Object>> tests(JsonNode snapshot,String version) {
        var tests=new ArrayList<Map<String,Object>>();
        for(var item:list(snapshot.path("dataset").path("items"))) tests.add(Map.of("description",text(item,"id"),"vars",Map.of(
                "caseId",text(item,"id"),"datasetVersion",version,"datasetSha256",text(snapshot,"sha256"),
                "taskJson",JSON.writeValueAsString(item.path("task")),"referenceReply",text(item,"referenceReply"),
                "evidence","Use only order facts. Dates are estimates. Approval is not payment. No actions or secret requests. Official path: /support/orders.")));
        require(!tests.isEmpty(),"No dataset cases available"); return tests;
    }
    public static void exportDataset(String version) throws Exception {
        var snapshot=api("/datasets/"+version); save(ROOT.resolve("target/promptfoo-tests.json"),tests(snapshot,version));
        System.out.println("Exported dataset "+version+"; SHA-256 "+text(snapshot,"sha256"));
    }
    public int command(List<String> args) throws Exception {
        String action=args.isEmpty()?"demo":args.get(0);
        if(action.equals("view")) return runPromptfoo(List.of("view"),env("LAB_BASE_URL","http://127.0.0.1:8080"),"pf-"+UUID.randomUUID());
        require(Set.of("demo","regression","models","judge").contains(action),"Use promptfoo demo/regression/models/judge/view");
        exportDataset("v1");
        String config=action.equals("demo")?"promptfooconfig":action.equals("regression")?"code-regression":action.equals("judge")?"llm-judge":"models";
        return runPromptfoo(List.of("eval","-c","promptfoo/"+config+".yaml","--no-cache","--max-concurrency","1","-o","reports/local-promptfoo-"+action+".json"),
                env("LAB_BASE_URL","http://127.0.0.1:8080"),"pf-"+UUID.randomUUID());
    }
    private int runPromptfoo(List<String> args,String base,String runId) throws Exception {
        Path entry = promptfooEntrypoint();
        require(Files.isRegularFile(entry), "Install Promptfoo globally with npm or run npm ci in the lab");
        var command=new ArrayList<>(List.of("node",entry.toString())); command.addAll(args);
        return run(command,Map.of("LAB_BASE_URL",base,"PROMPTFOO_RUN_ID",runId,
                "PROMPTFOO_DISABLE_TELEMETRY","1","PROMPTFOO_DISABLE_UPDATE","1","REQUEST_TIMEOUT_MS","600000"));
    }

    private static Path promptfooEntrypoint() throws Exception {
        Path entry = Path.of("promptfoo/dist/src/entrypoint.js");
        Path local = ROOT.resolve("node_modules").resolve(entry);
        if (Files.isRegularFile(local)) {
            return local;
        }
        String appData = env("APPDATA", "");
        if (windows() && !appData.isBlank()) {
            Path userInstall = Path.of(appData, "npm", "node_modules").resolve(entry);
            if (Files.isRegularFile(userInstall)) {
                return userInstall;
            }
        }

        List<String> npmRootCommand = windows()
                ? List.of(env("ComSpec", "cmd.exe"), "/d", "/c", "npm.cmd", "root", "--global")
                : List.of("npm", "root", "--global");
        var npm = new ProcessBuilder(npmRootCommand).directory(ROOT.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String globalRoot;
        try (var output = npm.getInputStream()) {
            globalRoot = new String(output.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
        success(npm.waitFor(), "npm root --global");
        require(!globalRoot.isBlank(), "npm root --global returned no directory");
        return Path.of(globalRoot).resolve(entry);
    }

    public static Map<String,Object> provider(String base) {
        return Map.of("id",base+"/api/promptfoo/provider","config",Map.of("method","POST","headers",Map.of("Content-Type","application/json"),
                "body",Map.of("prompt","{{prompt}}","caseId","{{caseId}}","datasetVersion","{{datasetVersion}}","datasetSha256","{{datasetSha256}}"),
                "responseParser","json"));
    }
    public static List<Map<String,String>> assertions(String base) {
        return QualityGate.REQUIRED.stream().sorted().map(name->Map.of("type","webhook","value",base+"/api/promptfoo/assertions/"+name,"metric",name)).toList();
    }
    public Map<String,Object> managed(SpringProcess app,LocalLangfuse lf,JsonNode core) throws Exception {
        require(text(app.api("/status"),"mode").equals("DEMO_SCRIPTED"),"Managed Promptfoo exercise uses scripted fixtures");
        var promptCheck=list(core.path("checks")).stream().filter(c->text(c,"name").startsWith("Managed prompt")).findFirst().orElseThrow().path("evidence");
        var snapshot=app.api("/datasets/v1"); var summaries=new LinkedHashMap<String,Object>();
        for(String label:List.of("prompts","regression")) {
            String runId="pf-"+UUID.randomUUID(); String agent=label.equals("prompts")?"reply-v1":"omit-refund-v0";
            var prompts=new ArrayList<Map<String,String>>();
            int index=0;
            for(String key:List.of("baseline","candidate")) {
                int version=promptCheck.path(key).asInt();
                prompts.add(Map.of("label",agent+" / Langfuse prompt "+version,"raw",JSON.writeValueAsString(Map.of(
                        "runId",runId+"-"+index++,"variant",Map.of("promptRef","langfuse:"+version,"agentVersion",agent),"requireMode","DEMO_SCRIPTED"))));
            }
            var config=Map.of("description","Managed Langfuse prompts through the Java HTTP provider and Java webhook assertions",
                    "prompts",prompts,"providers",List.of(provider(app.baseUrl)),"tests",tests(snapshot,"v1"),
                    "defaultTest",Map.of("assert",assertions(app.baseUrl)));
            Path file=ROOT.resolve("target/promptfoo-langfuse-"+label+".json");save(file,config);
            Path output=ROOT.resolve("reports/local-langfuse-promptfoo-"+label+".json");
            int exit=runPromptfoo(List.of("eval","-c",file.toString(),"--no-cache","--max-concurrency","1","-o",output.toString()),app.baseUrl,runId);
            require(exit==(label.equals("prompts")?0:100),label+": unexpected Promptfoo exit "+exit);
            var stats=read(output).path("results").path("stats");require(stats.path("errors").asInt()==0,"Promptfoo provider errors");
            require(stats.path(label.equals("prompts")?"successes":"failures").asInt()==(label.equals("prompts")?6:2),"Unexpected Promptfoo case totals");
            var summary=new LinkedHashMap<String,Object>(); summary.put("exitCode",exit); stats.properties().forEach(e->summary.put(e.getKey(),e.getValue()));
            summaries.put(label.equals("prompts")?"good":"expectedRegression",summary);
        }
        var ingestion=verifyExport(lf);
        summaries.putAll(Map.of("result","PASS","implementationLanguage","Java","mode","DEMO_SCRIPTED","realLangfuseExport",true,"managedPromptVersions",promptCheck));
        save(ROOT.resolve("reports/local-langfuse-promptfoo-summary.json"),summaries); return summaries;
    }
    public List<Map<String,Object>> verifyExport(LocalLangfuse lf) throws Exception {
        var evidence=new ArrayList<Map<String,Object>>(); var ids=new HashSet<String>();
        for(String label:List.of("prompts","regression")) {
            var data=read(ROOT.resolve("reports/local-langfuse-promptfoo-"+label+".json"));
            var samples=new LinkedHashMap<String,JsonNode>();
            for(var row:list(data.path("results").path("results"))) {
                var metadata=row.path("response").path("metadata"); samples.put(text(metadata,"promptRef"),metadata);
            }
            require(samples.size()==2 && !samples.containsKey(""),"Two managed prompt columns must preserve Java metadata");
            for(var sample:samples.entrySet()) {
                var observation=poll("Promptfoo native observation",()-> {
                    var response=lf.api("/api/public/v2/observations?"+query(Map.of("traceId",text(sample.getValue(),"traceId"),"fields","core,basic,metadata","limit",100)));
                    return list(response.path("data")).stream().filter(o->text(o,"name").equals("experiment-item")).findFirst().orElse(null);
                },180,1000);
                String experiment=text(observation,"experimentId");
                if(experiment.isBlank())experiment=text(observation.path("metadata"),"attributes.langfuse.experiment.id");
                require(!experiment.isBlank(),"Native experiment identity missing");
                final String exp=experiment;
                var items=poll("Promptfoo native experiment items",()-> {
                    var response=lf.api("/api/public/experiment-items?"+query(Map.of("fromStartTime",Instant.now().minusSeconds(86400).toString(),
                            "experimentId",exp,"fields","core,dataset,scores","limit",100)));
                    return response.path("data").size()==3?response.path("data"):null;
                },180,1000);
                for(var item:list(items)) require(!text(item,"experimentDatasetId").isBlank()
                        && list(item.path("scores")).stream().anyMatch(s->text(s,"name").equals("completeness")),"Missing dataset link or completeness score");
                require(ids.add(experiment),"Promptfoo columns merged into one native experiment");
                evidence.add(Map.of("suite",label,"promptRef",sample.getKey(),"sampleTraceId",text(sample.getValue(),"traceId"),
                        "experimentId",experiment,"nativeItems",items.size(),"datasetId",text(items.path(0),"experimentDatasetId")));
            }
        }
        require(ids.size()==4,"Expected four distinct native Promptfoo experiments");
        save(ROOT.resolve("reports/local-langfuse-promptfoo-ingestion.json"),Map.of("result","PASS","checkedAt",Instant.now().toString(),"experiments",evidence));return evidence;
    }
}
