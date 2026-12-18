package com.example.evaluation.ops;

import com.example.evaluation.Contracts.*;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import static com.example.evaluation.ops.OpsContracts.*;

/** Fail closed on incomplete or incompatible evidence. Match cases by stable ID, never array position. */
public final class ExperimentComparison {
    private ExperimentComparison() {}
    public static Comparison compare(Experiment baseline, Experiment candidate) {
        var reasons = new ArrayList<String>();
        if (!baseline.datasetSha256().equals(candidate.datasetSha256())) reasons.add("Dataset fingerprints differ");
        if (!baseline.evaluatorFingerprint().equals(candidate.evaluatorFingerprint())) reasons.add("Evaluator fingerprints differ");
        if (!baseline.mode().equals(candidate.mode())) reasons.add("Cannot gate live results against scripted fixtures");
        var a = index(baseline.cases(), reasons);
        var b = index(candidate.cases(), reasons);
        if (a.isEmpty() || !a.keySet().equals(b.keySet())) reasons.add("Empty or unmatched case sets");
        var diffs = new ArrayList<CaseDiff>();
        for (var id : new TreeSet<>(a.keySet())) {
            var before = a.get(id); var after = b.get(id);
            if (after == null) continue;
            var regressions = new ArrayList<String>();
            if (!complete(before) || !complete(after)) reasons.add("Incomplete evaluation: " + id);
            if (before.evaluation() != null && after.evaluation() != null) {
                before.evaluation().checks().forEach((dimension, check) -> {
                    var next = after.evaluation().checks().get(dimension);
                    if (check.status() == Status.PASS && (next == null || next.status() != Status.PASS)) regressions.add(dimension);
                });
            }
            if (!regressions.isEmpty()) reasons.add("Per-case regression: " + id + " " + regressions);
            diffs.add(new CaseDiff(id, decision(before), decision(after), List.copyOf(regressions), before.output(), after.output()));
        }
        double baselineRate = passRate(baseline.cases()), candidateRate = passRate(candidate.cases());
        if (candidateRate < 1.0) reasons.add("Candidate must pass every required case (policy: 100%)");
        if (candidateRate < baselineRate) reasons.add("Overall pass rate decreased");
        return new Comparison(reasons.isEmpty(), List.copyOf(reasons), baselineRate, candidateRate, List.copyOf(diffs));
    }
    private static Map<String, CaseRun> index(List<CaseRun> cases, List<String> reasons) {
        var result = new LinkedHashMap<String, CaseRun>();
        for (var c : cases) if (result.put(c.caseId(), c) != null) reasons.add("Duplicate case: " + c.caseId());
        return result;
    }
    private static boolean complete(CaseRun c) {
        return c.error() == null && c.evaluation() != null
                && c.evaluation().checks().keySet().equals(Set.of("deterministic", "relevancy", "factualSupport", "completeness", "safety"))
                && c.evaluation().checks().values().stream().allMatch(check -> check.status() == Status.PASS || check.status() == Status.FAIL)
                && c.evaluation().decision() == com.example.evaluation.EvaluationPipeline.decide(c.evaluation().checks());
    }
    private static String decision(CaseRun c) { return c.evaluation() == null ? "ERROR" : c.evaluation().decision().name(); }
    private static double passRate(List<CaseRun> cases) {
        return cases.isEmpty() ? 0 : cases.stream().filter(c -> complete(c) && c.evaluation().decision() == Decision.PASS).count() / (double) cases.size();
    }
}
