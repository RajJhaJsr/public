package com.example.evaluation.tools;

import tools.jackson.databind.JsonNode;
import java.util.*;
import static com.example.evaluation.tools.ToolSupport.*;

/** Saved-file release policy; malformed or incomplete evidence fails closed. */
public final class QualityGate {
    public static final Set<String> REQUIRED = Set.of("deterministic", "relevancy", "factualSupport", "completeness", "safety");
    public record Regression(String caseId, String dimension) {}
    public record Result(boolean passed, double baselinePassRate, double candidatePassRate,
                         List<Regression> regressions, List<String> reasons) {}
    private QualityGate() {}
    public static Result compare(JsonNode baseline, JsonNode candidate) {
        var reasons = new ArrayList<String>(); var regressions = new ArrayList<Regression>();
        for (String key : List.of("datasetSha256", "evaluatorFingerprint", "mode")) {
            String value = text(baseline, key);
            if (value.isBlank() || !value.equals(text(candidate, key))) reasons.add("Missing or different " + key);
        }
        var a = index(baseline, "baseline", reasons); var b = index(candidate, "candidate", reasons);
        if (!a.keySet().equals(b.keySet())) reasons.add("Unmatched case sets");
        a.forEach((id, before) -> REQUIRED.stream().sorted().forEach(d -> {
            if (status(before, d).equals("PASS") && !status(b.get(id), d).equals("PASS")) regressions.add(new Regression(id, d));
        }));
        double before = rate(a), after = rate(b);
        if (after < 1) reasons.add("Candidate must pass every required case (policy: 100%)");
        if (after < before) reasons.add("Overall pass rate decreased");
        if (!regressions.isEmpty()) reasons.add("Per-case regressions");
        return new Result(reasons.isEmpty(), before, after, List.copyOf(regressions), List.copyOf(reasons));
    }
    private static Map<String,JsonNode> index(JsonNode run, String label, List<String> reasons) {
        var result = new LinkedHashMap<String,JsonNode>();
        var cases = run == null ? null : run.get("cases");
        if (cases == null || !cases.isArray() || cases.isEmpty()) reasons.add(label + ": empty/missing cases");
        for (var item : list(cases)) {
            String id = text(item, "caseId");
            if (id.isBlank() || result.put(id, item) != null) reasons.add(label + ": missing/duplicate case ID");
            if (!complete(item)) reasons.add(label + "/" + id + ": incomplete evaluation");
        }
        return result;
    }
    private static String status(JsonNode item, String dimension) {
        return item == null ? "" : text(item.path("evaluation").path("checks").path(dimension), "status");
    }
    private static boolean complete(JsonNode c) {
        if (!c.path("error").isMissingNode() && !c.path("error").isNull()) return false;
        var checks = c.path("evaluation").path("checks");
        var names = new HashSet<String>(); checks.properties().forEach(e -> names.add(e.getKey()));
        if (!REQUIRED.equals(names) || REQUIRED.stream().anyMatch(d -> !Set.of("PASS","FAIL").contains(status(c,d)))) return false;
        String expected = REQUIRED.stream().anyMatch(d -> status(c,d).equals("FAIL")) ? "FAIL" : "PASS";
        return text(c.path("evaluation"), "decision").equals(expected);
    }
    private static double rate(Map<String,JsonNode> cases) {
        return cases.isEmpty() ? 0 : cases.values().stream().filter(c -> complete(c)
                && text(c.path("evaluation"), "decision").equals("PASS")).count() / (double) cases.size();
    }
}
