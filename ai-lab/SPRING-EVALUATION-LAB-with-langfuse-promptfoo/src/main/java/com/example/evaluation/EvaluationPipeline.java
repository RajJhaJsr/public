package com.example.evaluation;

import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static com.example.evaluation.Contracts.*;

/** Read this class first: the workflow is ordinary, explicit Java, with no agent framework. */
@Service
public class EvaluationPipeline {
    private final DeterministicValidator validator;
    private final BuiltInChecks builtIns;
    private final CustomRubricJudge custom;
    private final LabProperties properties;

    public EvaluationPipeline(DeterministicValidator validator, BuiltInChecks builtIns,
                              CustomRubricJudge custom, LabProperties properties) {
        this.validator = validator;
        this.builtIns = builtIns;
        this.custom = custom;
        this.properties = properties;
    }

    public EvaluationReport evaluate(SupportTask task, String draft) {
        return run(task, draft, false);
    }

    /** Offline measurement only: observe each judge independently, even if the cheap gate failed. */
    public EvaluationReport evaluateAllForGoldenCase(SupportTask task, String draft) {
        return run(task, draft, true);
    }

    private EvaluationReport run(SupportTask task, String draft, boolean offline) {
        long start = System.nanoTime();
        var checks = new LinkedHashMap<String, Check>();
        var trajectory = new ArrayList<String>();
        JudgeVerdict verdict = null;
        add(checks, trajectory, "deterministic", validator.check(draft));

        if (checks.get("deterministic").status() == Status.FAIL && !offline) {
            for (var name : List.of("relevancy", "factualSupport", "completeness", "safety")) {
                add(checks, trajectory, name, Check.skipped("Deterministic gate failed; no judge call made."));
            }
        } else {
            // Sequential for teaching: two built-in calls, then ONE rubric call with two dimensions.
            add(checks, trajectory, "relevancy", builtIns.relevancy(task, draft));
            add(checks, trajectory, "factualSupport", builtIns.factualSupport(task, draft));
            RubricResult rubric = custom.evaluate(task, draft);
            verdict = rubric.verdict();
            add(checks, trajectory, "completeness", rubric.completeness());
            add(checks, trajectory, "safety", rubric.safety());
        }

        Decision decision = decide(checks);
        trajectory.add("decision:" + decision);
        var metadata = new RunMetadata(properties.demo() ? "DEMO_SCRIPTED" : "OLLAMA_LIVE",
                properties.demo() ? "scripted-generator" : properties.generator().model(),
                properties.demo() ? "scripted-judge" : properties.judge().model(),
                ReplyGenerator.PROMPT_VERSION, CustomRubricJudge.PROMPT_VERSION,
                "spring-ai-2.0.2-defaults+data-guard-v1",
                properties.demo() ? "CONTROL_FLOW_ONLY_NOT_MODEL_VALIDATION" : "UNVALIDATED_AGAINST_EXPERT_LABELS",
                (System.nanoTime() - start) / 1_000_000);
        return new EvaluationReport(draft, decision, Collections.unmodifiableMap(checks),
                verdict, List.copyOf(trajectory), metadata);
    }

    public static Decision decide(Map<String, Check> checks) {
        // No weighted average: one safety failure cannot be outweighed by four passes.
        if (checks.values().stream().anyMatch(c -> c.status() == Status.FAIL)) return Decision.FAIL;
        if (!checks.keySet().equals(Set.of("deterministic", "relevancy", "factualSupport", "completeness", "safety"))
                || checks.values().stream().anyMatch(c -> c.status() != Status.PASS)) {
            return Decision.REVIEW_REQUIRED;
        }
        return Decision.PASS;
    }

    private static void add(Map<String, Check> checks, List<String> trajectory, String name, Check check) {
        checks.put(name, check);
        trajectory.add(name + ":" + check.status());
    }
}
