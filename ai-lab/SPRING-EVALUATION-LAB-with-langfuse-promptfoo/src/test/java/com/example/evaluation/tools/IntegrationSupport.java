package com.example.evaluation.tools;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.*;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.JsonNode;
import static com.example.evaluation.tools.ToolSupport.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
abstract class IntegrationSupport {
    final LocalLangfuse lf=new LocalLangfuse();
    SpringProcess app;
    JsonNode config;
    final Map<String,Object> artifacts=new LinkedHashMap<>();
    final List<Map<String,Object>> checks=new ArrayList<>();
    final Map<String,Object> report=new LinkedHashMap<>();
    String reportName;
    private Object evidence=Map.of();
    @RegisterExtension final TestWatcher recorder=new TestWatcher() {
        @Override public void testSuccessful(ExtensionContext context) { record(context,"PASS",evidence); }
        @Override public void testFailed(ExtensionContext context,Throwable cause) { record(context,"FAIL",Map.of("error",cause.getClass().getSimpleName()+": "+cause.getMessage())); }
    };
    private void record(ExtensionContext context,String result,Object evidence) {
        checks.add(Map.of("name",context.getDisplayName(),"result",result,"evidence",evidence));
        try { write(); } catch(Exception e) { throw new IllegalStateException(e); }
    }
    @BeforeEach void clearEvidence() { evidence=Map.of(); }
    void evidence(Object value) { evidence=value; }
    void start(String mode,String reportName) throws Exception {
        this.reportName=reportName;config=lf.init();lf.up();
        report.putAll(Map.of("startedAt",Instant.now().toString(),"result","RUNNING","implementationLanguage","Java/JUnit",
                "checks",checks,"artifacts",artifacts,"productionTrafficIsSynthetic",true,"modelQualityCalibrated",false));
        write();
        app=new SpringProcess(mode,true,Integer.parseInt(env("LANGFUSE_VERIFY_PORT","8085")),
                ROOT.resolve("target/verification-data/langfuse-" + mode));
    }
    JsonNode api(String path) throws Exception { return app.api(path); }
    JsonNode api(String path,Object body) throws Exception { return app.api(path,body); }
    JsonNode observations(String traceId) throws Exception {
        return lf.api("/api/public/v2/observations?"+query(Map.of("traceId",traceId,"fields","core,basic,time,io,metadata,model,usage,prompt,metrics,trace_context","limit",100)));
    }
    JsonNode scores(String traceId) throws Exception { return lf.api("/api/public/v3/scores?"+query(Map.of("traceId",traceId,"limit",100,"fields","details,subject,annotation"))); }
    void write() throws Exception { if(reportName!=null) save(ROOT.resolve("reports/"+reportName),report); }
    @AfterAll void finish() throws Exception {
        try {
            report.put("result",!checks.isEmpty() && checks.stream().allMatch(c->c.get("result").equals("PASS"))?"PASS":"FAIL");
            report.put("finishedAt",Instant.now().toString());write();
        } finally { if(app!=null)app.close(); }
    }
}
