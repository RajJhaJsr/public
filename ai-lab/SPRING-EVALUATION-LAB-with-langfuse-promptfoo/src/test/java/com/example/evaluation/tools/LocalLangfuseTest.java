package com.example.evaluation.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;

class LocalLangfuseTest {
    @TempDir Path root;
    @Test void initializationPreservesExistingCredentialsAndRecreatesMissingCompanionFiles() throws Exception {
        var lf=new LocalLangfuse(root);var first=lf.init();
        byte[] config=Files.readAllBytes(root.resolve(".local/langfuse.json"));
        Files.delete(root.resolve(".local/langfuse-spring.properties"));
        var again=lf.init();assertThat(again).isEqualTo(first);
        assertThat(Files.readAllBytes(root.resolve(".local/langfuse.json"))).isEqualTo(config);
        assertThat(Files.exists(root.resolve(".local/langfuse-spring.properties"))).isTrue();
        assertThat(lf.compose("stop")).doesNotContain("down","--volumes");
    }
}
