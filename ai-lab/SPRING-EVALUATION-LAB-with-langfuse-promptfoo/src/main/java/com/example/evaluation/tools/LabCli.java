package com.example.evaluation.tools;

import java.nio.file.*;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.tools.ToolSupport.*;

/** Java entry point for every local tool; run lab.cmd help (Windows) or sh lab help. */
public final class LabCli {
    private LabCli() {}
    public static void main(String[] args) {
        int code;
        try { code=execute(args); }
        catch (Exception e) { System.err.println(e.getClass().getSimpleName()+": "+e.getMessage()); code=2; }
        System.exit(code);
    }
    static int execute(String[] args) throws Exception {
        var a=List.of(args);
        if (a.isEmpty() || a.get(0).equals("help")) { help(); return 0; }
        return switch(a.get(0)) {
            case "quality-gate" -> {
                require(a.size()==3,"Use: lab quality-gate baseline.json candidate.json");
                var result=QualityGate.compare(read(Path.of(a.get(1))),read(Path.of(a.get(2)))); print(result); yield result.passed()?0:1;
            }
            case "ci" -> ci();
            case "experiments" -> experiments(a);
            case "datasets" -> { PromptfooRunner.exportDataset(value(a,"--dataset","v1")); yield 0; }
            case "promptfoo" -> new PromptfooRunner().command(a.subList(1,a.size()));
            case "langfuse" -> langfuse(a.subList(1,a.size()));
            case "golden" -> golden(a);
            case "smoke" -> integration("PackagedApplicationIT",false);
            case "report" -> {
                VerificationReport.write(a.contains("--with-promptfoo"),"LangfuseCoreIT,LangfuseLiveIT"+(a.contains("--with-promptfoo")?",PromptfooLangfuseIT":""));
                yield 0;
            }
            case "diagram" -> { DiagramRenderer.render(); yield 0; }
            default -> throw new IllegalArgumentException("Unknown command. Run lab help.");
        };
    }
    private static int langfuse(List<String> a) throws Exception {
        var lf=new LocalLangfuse(); String action=a.isEmpty()?"status":a.get(0);
        switch(action) {
            case "init" -> { lf.init(); System.out.println("Configuration ready; .local/LANGFUSE-LOGIN.txt contains your login."); }
            case "up" -> lf.up();
            case "models" -> { lf.up(); lf.models(); }
            case "idle" -> lf.idle();
            case "bootstrap" -> { lf.up(); new LangfuseBootstrap(lf).configure(); }
            case "status" -> { return run(lf.compose("ps"),Map.of()); }
            case "stop" -> { return run(lf.compose("stop"),Map.of()); }
            case "logs" -> { return run(lf.compose("logs","--tail","100","langfuse-web","langfuse-worker"),Map.of()); }
            case "lab", "live" -> {
                lf.up(); boolean live=action.equals("live") || a.contains("--live");
                Path dataDir = ROOT.resolve(".local/java-verification").resolve(live ? "interactive-live" : "interactive-demo");
                try (var app=new SpringProcess(live?"ollama":"demo",true,Integer.parseInt(value(a,"--port","8080")),dataDir)) {
                    Runtime.getRuntime().addShutdownHook(new Thread(app::close));
                    System.out.println("Spring ready: "+app.baseUrl+" ("+(live?"OLLAMA_LIVE":"DEMO_SCRIPTED")+"); Ctrl+C stops this app.");
                    return app.waitFor();
                }
            }
            case "e2e", "e2e-live", "online", "verify", "promptfoo" -> {
                String classes=switch(action) {
                    case "e2e" -> "LangfuseCoreIT";
                    case "e2e-live" -> "LangfuseLiveIT";
                    case "online" -> "LangfuseOnlineIT";
                    case "promptfoo" -> "LangfuseCoreIT,PromptfooLangfuseIT";
                    default -> a.contains("--core-only")?"LangfuseCoreIT":a.contains("--live-only")?"LangfuseLiveIT":"LangfuseCoreIT,LangfuseLiveIT";
                };
                if (action.equals("verify") && a.contains("--with-promptfoo")) classes+=",PromptfooLangfuseIT";
                int result=integration(classes,true);
                if (result==0 && action.equals("verify")) VerificationReport.write(a.contains("--with-promptfoo"),classes);
                return result;
            }
            default -> throw new IllegalArgumentException("Use langfuse init/up/models/idle/bootstrap/status/stop/logs/lab/live/e2e/e2e-live/online/verify/promptfoo");
        }
        return 0;
    }
    public static int integration(String classes,boolean docker) throws Exception {
        if (docker) new LocalLangfuse().up();
        var command=new ArrayList<String>();
        if (windows()) command.addAll(List.of(env("ComSpec","cmd.exe"),"/d","/c","mvnw.cmd")); else command.addAll(List.of("sh","mvnw"));
        command.addAll(List.of("-B","-P","langfuse-e2e","-Dit.test="+classes,"failsafe:integration-test","failsafe:verify"));
        return run(command,Map.of("MAVEN_OPTS",env("MAVEN_OPTS","-Xms32m -Xmx192m -XX:+UseSerialGC")));
    }
    private static int experiments(List<String> a) throws Exception {
        String dataset=value(a,"--dataset","v1");
        var baseline=api("/experiments",Map.of("name","baseline","datasetVersion",dataset,"variant",variant(a,"reply-v1")));
        var candidate=api("/experiments",Map.of("name","candidate","datasetVersion",dataset,"variant",variant(a,value(a,"--candidate-agent","reply-v2"))));
        var gate=QualityGate.compare(baseline,candidate);
        save(ROOT.resolve("reports/local-baseline.json"),baseline);save(ROOT.resolve("reports/local-candidate.json"),candidate);save(ROOT.resolve("reports/local-comparison.json"),gate);print(gate);
        if (a.contains("--expect-regression")) { require(!gate.passed() && !gate.regressions().isEmpty(),"Expected per-case regression was not detected"); return 0; }
        return gate.passed()?0:1;
    }
    private static Map<String,String> variant(List<String> a,String agent) {
        var value=new LinkedHashMap<String,String>();value.put("promptRef",value(a,"--prompt","local:v1"));value.put("agentVersion",agent);
        if(a.contains("--model"))value.put("model",value(a,"--model",""));return value;
    }
    private static int ci() throws Exception {
        var baseline=read(Path.of(env("EVAL_BASELINE","evaluation/baseline.demo.json")));
        var variant=new LinkedHashMap<String,String>(Map.of("promptRef",env("EVAL_PROMPT","local:v1"),"agentVersion",env("EVAL_AGENT_VERSION","reply-v2")));
        if(!env("EVAL_MODEL","").isBlank())variant.put("model",env("EVAL_MODEL",""));
        var candidate=api("/experiments",Map.of("name","ci-candidate","datasetVersion",text(baseline,"datasetVersion"),"variant",variant));
        var result=QualityGate.compare(baseline,candidate);save(ROOT.resolve("reports/local-ci-candidate.json"),candidate);save(ROOT.resolve("reports/local-ci-gate.json"),result);print(result);return result.passed()?0:1;
    }
    private static int golden(List<String> a) throws Exception {
        var report=request(value(a,"--base-url",env("LAB_BASE_URL","http://127.0.0.1:8080"))+"/api/golden","POST",Map.of(),Map.of(),Integer.parseInt(value(a,"--timeout","2400")));
        save(Path.of(value(a,"--output","reports/local-golden.json")),report);print(report.path("metrics"));
        boolean failure=false;
        for(var entry:report.path("metrics").properties())for(String field:List.of("falsePositive","falseNegative","errors","skipped")) failure|=entry.getValue().path(field).asInt()>0;
        return a.contains("--strict") && failure?1:0;
    }
    public static String value(List<String> a,String flag,String fallback) {
        int i=a.indexOf(flag); if(i<0)return fallback;require(i+1<a.size(),flag+" requires a value");return a.get(i+1);
    }
    private static void print(Object value) { System.out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value)); }
    private static void help() {
        System.out.println("""
                Java evaluation lab (run from the project directory)
                  lab langfuse init | up | models | bootstrap | status | logs | stop | idle
                  lab langfuse lab | live [--port 8080]
                  lab langfuse verify [--core-only | --live-only] [--with-promptfoo]
                  lab langfuse e2e | e2e-live | online | promptfoo
                  lab experiments [--candidate-agent omit-refund-v0 --expect-regression]
                  lab quality-gate baseline.json candidate.json
                  lab ci
                  lab datasets [--dataset v1]
                  lab promptfoo demo | regression | models | judge | view
                  lab golden [--strict] [--output reports/local-golden.json]
                  lab smoke
                  lab report [--with-promptfoo]
                  lab diagram
                Langfuse verification needs Docker and local models, but no host Node/Python.
                Promptfoo commands need Node and a global npm or project-local installation of Promptfoo.
                """);
    }
}
