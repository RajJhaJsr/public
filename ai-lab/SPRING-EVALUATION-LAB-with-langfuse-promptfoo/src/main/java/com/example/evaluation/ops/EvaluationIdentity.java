package com.example.evaluation.ops;

import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.*;

/** Hash the packaged source, normalizing line endings so Windows/Linux builds agree. */
public final class EvaluationIdentity {
    private EvaluationIdentity() {}
    public static String sources(String... names) {
        var sources = new TreeMap<String, String>();
        for (var name : names) {
            try (var in = new ClassPathResource("evaluation-sources/com/example/evaluation/" + name + ".java").getInputStream()) {
                sources.put(name, new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n"));
            } catch (IOException e) { throw new IllegalStateException("Packaged evaluation source missing", e); }
        }
        return ArtifactStore.hash(sources);
    }
    public static String evaluators() { return sources("DeterministicValidator", "BuiltInChecks", "CustomRubricJudge",
            "EvaluationPipeline", "StrictBinaryChatModel", "EvidenceFactory", "JsonSupport", "ModelConfiguration",
            "DemoFixtureModel", "GoldenDataset", "ops/EvaluationIdentity"); }
    public static String fixtures() {
        try (var in = new ClassPathResource("data/golden-cases.json").getInputStream()) {
            return ArtifactStore.hash(com.example.evaluation.JsonSupport.JSON.readTree(in));
        } catch (IOException e) { throw new IllegalStateException("Scripted evaluator fixtures missing", e); }
    }
    public static String code() { return sources("ops/VariantExecutor", "ReplyGenerator", "ModelConfiguration"); }
}
