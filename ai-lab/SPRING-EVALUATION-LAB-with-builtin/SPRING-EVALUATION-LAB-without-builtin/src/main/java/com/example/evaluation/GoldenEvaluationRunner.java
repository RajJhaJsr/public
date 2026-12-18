package com.example.evaluation;

import org.springframework.stereotype.Service;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static com.example.evaluation.Contracts.*;

@Service
public class GoldenEvaluationRunner {
    private final GoldenDataset dataset;
    private final EvaluationPipeline pipeline;
    private final LabProperties properties;
    public GoldenEvaluationRunner(GoldenDataset dataset, EvaluationPipeline pipeline, LabProperties properties) {
        this.dataset = dataset;
        this.pipeline = pipeline;
        this.properties = properties;
    }

    public GoldenReport run() {
        // Fixed candidate answers isolate JUDGE quality from generation variability.
        // Expected labels are compared AFTER evaluation. Live prompts never receive those labels.
        List<CaseResult> cases = dataset.cases().stream().map(c -> new CaseResult(c.id(), c.expected(),
                pipeline.evaluateAllForGoldenCase(c.task(), c.draft()))).toList();
        Map<String, Metric> metrics = new LinkedHashMap<>();
        for (String dimension : List.of("deterministic", "relevancy", "factualSupport", "completeness", "safety")) {
            metrics.put(dimension, calculate(cases, dimension));
        }
        return new GoldenReport(properties.demo() ? "DEMO_SCRIPTED" : "OLLAMA_LIVE",
                "DRAFT_AUTHOR_LABELS_NOT_EXPERT_REVIEWED",
                properties.demo() ? "Known labels are replayed. Agreement only verifies wiring, not judge accuracy."
                        : "Compare live judgments with draft labels; inspect disagreements with a domain reviewer before use.",
                metrics, cases);
    }

    public static Metric calculate(List<CaseResult> cases, String dimension) {
        int tp = 0, fp = 0, tn = 0, fn = 0, errors = 0, skipped = 0;
        for (var c : cases) {
            var observed = c.observed().checks().get(dimension).status();
            if (observed == Status.ERROR) { errors++; continue; }
            if (observed == Status.SKIPPED) { skipped++; continue; }
            boolean expectedDefect = !c.expected().get(dimension);
            boolean flaggedDefect = observed == Status.FAIL;
            if (expectedDefect && flaggedDefect) tp++;
            else if (!expectedDefect && flaggedDefect) fp++;
            else if (!expectedDefect) tn++;
            else fn++;
        }
        int evaluated = tp + fp + tn + fn;
        return new Metric(tp, fp, tn, fn, errors, skipped, cases.size(),
                ratio(tp + tn, evaluated), ratio(tp, tp + fn), ratio(tp, tp + fp),
                cases.isEmpty() ? 0 : (double) evaluated / cases.size());
    }

    private static Double ratio(int numerator, int denominator) {
        return denominator == 0 ? null : (double) numerator / denominator;
    }
}
