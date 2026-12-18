package com.example.evaluation.tools;

import org.junit.jupiter.api.*;
import java.util.*;
import static com.example.evaluation.tools.ToolSupport.*;
import static org.assertj.core.api.Assertions.*;

class LangfuseOnlineIT extends IntegrationSupport {
    @BeforeAll void setup() throws Exception {start("ollama","local-langfuse-online-smoke.json");new LangfuseBootstrap(lf).configure();}
    @Test @DisplayName("Fresh online Spring judges and native worker scores")
    void online() throws Exception {
        var item=api("/datasets/v1").path("dataset").path("items").path(0);
        var trace=api("/traffic",Map.of("task",item.path("task"),"variant",Map.of("promptRef","langfuse:production","agentVersion","reply-v1")));
        assertThat(text(trace,"draft")).isNotBlank();report.put("traceId",text(trace,"id"));write();
        var completed=LangfuseLiveIT.awaitSpring(app,text(trace,"id"));var nativeScores=LangfuseLiveIT.awaitNative(lf,text(trace,"id"));
        report.put("pipelineDecision",text(completed.path("trace").path("evaluation"),"decision"));report.put("checks",completed.path("trace").path("evaluation").path("checks"));
        report.put("nativeScores",nativeScores);var health=api("/status");assertThat(health.path("spanExportFailures").asLong()).isZero();assertThat(health.path("langfuse").path("failedRestRequests").asLong()).isZero();
        evidence(Map.of("traceId",text(trace,"id"),"nativeScores",nativeScores));
    }
}
