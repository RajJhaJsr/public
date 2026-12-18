package com.example.evaluation.tools;

import org.junit.jupiter.api.*;
import static com.example.evaluation.tools.ToolSupport.*;

/** Explicit opt-in: only this integration test launches Node (the actual Promptfoo CLI). */
class PromptfooLangfuseIT extends IntegrationSupport {
    @BeforeAll void setup() throws Exception {start("demo","local-java-promptfoo-e2e.json");}
    @Test @Order(1) @DisplayName("Promptfoo Java provider, Java assertions and four native experiments")
    void realPromptfoo() throws Exception {
        var core=read(ROOT.resolve("reports/local-langfuse-e2e.json"));require(text(core,"result").equals("PASS"),"Run LangfuseCoreIT first");
        evidence(new PromptfooRunner().managed(app,lf,core));
    }
    @Test @Order(2) @DisplayName("Java CLI runs the checked-in Promptfoo YAML")
    void documentedYamlCommand() throws Exception {
        org.assertj.core.api.Assertions.assertThat(run(cliCommand("promptfoo","demo"),java.util.Map.of("LAB_BASE_URL",app.baseUrl))).isZero();
        var result=read(ROOT.resolve("reports/local-promptfoo-demo.json")).path("results").path("stats");
        org.assertj.core.api.Assertions.assertThat(result.path("successes").asInt()).isEqualTo(6);
        org.assertj.core.api.Assertions.assertThat(result.path("errors").asInt()).isZero();evidence(result);
    }
}
