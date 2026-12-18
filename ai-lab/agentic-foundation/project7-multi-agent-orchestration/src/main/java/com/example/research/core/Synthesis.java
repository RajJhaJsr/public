package com.example.research.core;

import java.util.*;

import static com.example.research.core.Domain.*;

/**
 * Deterministic report assembler: the model never gets to silently drop or invent provenance.
 */
public final class Synthesis {
    private Synthesis() {
    }

    public static List<Claim> claims(List<Result> results) {
        return results.stream().flatMap(r -> r.claims().stream()).toList();
    }

    public static Report report(Request request, List<Result> results) {
        var grouped = new TreeMap<String, List<Claim>>();
        for (Claim c : claims(results)) grouped.computeIfAbsent(c.comparisonKey(), k -> new ArrayList<>()).add(c);
        var established = new ArrayList<Claim>();
        var contested = new ArrayList<Conflict>();
        for (var group : grouped.entrySet()) {
            var byValue = new TreeMap<java.math.BigDecimal, List<Claim>>();
            for (var c : group.getValue()) byValue.computeIfAbsent(c.value(), k -> new ArrayList<>()).add(c);
            var merged = new ArrayList<Claim>();
            for (var same : byValue.values()) {
                var first = same.getFirst();
                var sources = same.stream().flatMap(c -> c.sources().stream()).distinct().toList();
                String character = String.join("; ", same.stream().map(Claim::characterization).distinct().toList());
                merged.add(new Claim(first.id(), first.topic(), first.metric(), first.value(), first.unit(), first.period(), character, sources));
            }
            if (merged.size() > 1) contested.add(new Conflict(group.getKey(), merged));
            else established.add(merged.getFirst());
        }
        var coverage = new EnumMap<Topic, String>(Topic.class);
        for (var topic : request.topics()) {
            var rs = results.stream().filter(r -> r.task().topic() == topic).toList();
            boolean failure = rs.stream().anyMatch(r -> r.failure() != null), success = rs.stream().anyMatch(r -> r.status() == Status.SUCCESS), alternate = rs.stream().anyMatch(r -> r.task().role() == Role.ALTERNATIVE && r.status() == Status.SUCCESS);
            String state = rs.isEmpty() ? "MISSING" : failure ? (alternate ? "RECOVERED_WITH_SOURCE_GAP" : success || rs.stream().anyMatch(r -> r.status() == Status.PARTIAL) ? "PARTIAL" : "UNAVAILABLE") : success ? "COVERED" : "VALID_EMPTY";
            boolean missingPrimary = new Ports.ScriptedPlanner().initial(request).stream().filter(t -> t.topic() == topic).anyMatch(t -> rs.stream().noneMatch(x -> x.task().role() == t.role()));
            if (missingPrimary && state.equals("COVERED")) state = "PARTIAL_SCOPE";
            coverage.put(topic, state);
        }
        var failures = results.stream().map(Result::failure).filter(Objects::nonNull).toList();
        var b = new StringBuilder("# Financial investigation - synthetic evidence\n\n## Key findings first\n");
        coverage.forEach((k, v) -> b.append("- ").append(k).append(": ").append(v).append('\n'));
        b.append("\n- ").append(contested.size()).append(" unresolved comparison group(s). No investment recommendation.\n");
        for (var c : established)
            b.append("- ").append(c.metric()).append(": ").append(c.value()).append(' ').append(c.unit()).append(" (").append(c.period()).append("; ").append(c.characterization()).append("; sources ").append(c.sources().stream().map(Source::id).toList()).append(")\n");
        for (var conflict : contested)
            b.append("- Unresolved ").append(conflict.key()).append(": ").append(conflict.alternatives().stream().map(c -> c.value() + " " + c.unit() + " " + c.sources().stream().map(Source::id).toList()).toList()).append('\n');
        b.append("\n## Uncontested reported observations (not independently proven)\n\n| Topic | Metric | Value | Unit | Period | Characterization | Sources |\n|---|---|---:|---|---|---|---|\n");
        for (var c : established)
            b.append("| ").append(c.topic()).append(" | ").append(c.metric()).append(" | ").append(c.value()).append(" | ").append(c.unit()).append(" | ").append(c.period()).append(" | ").append(c.characterization()).append(" | ").append(c.sources().stream().map(Source::id).toList()).append(" |\n");
        b.append("\n## Contested claims - do not choose a winner\n");
        for (var x : contested) {
            b.append("\n**").append(x.key()).append("**\n");
            for (var c : x.alternatives())
                b.append("- ").append(c.value()).append(' ').append(c.unit()).append("; ").append(c.characterization()).append("; sources ").append(c.sources().stream().map(Source::id).toList()).append('\n');
        }
        b.append("\n## Evidence register\n");
        var sources = claims(results).stream().flatMap(c -> c.sources().stream()).distinct().sorted(Comparator.comparing(Source::id)).toList();
        for (var s : sources)
            b.append("- [").append(s.id()).append("] ").append(s.document()).append(" p.").append(s.page()).append(" - ").append(s.url()).append("; collected ").append(s.collected()).append("; published ").append(s.published()).append("; method: ").append(s.method()).append("; excerpt: ").append(s.excerpt()).append('\n');
        b.append("\n## Coverage gaps and failures\n");
        if (failures.isEmpty())
            b.append("- No access failures recorded. Empty results do not prove absence of evidence.\n");
        for (var f : failures)
            b.append("- ").append(f.code()).append("; query: ").append(f.attemptedQuery()).append("; attempts: ").append(f.attempts()).append("; alternative: ").append(f.alternative()).append('\n');
        return new Report(established, contested, coverage, failures, b.toString());
    }

    /**
     * Key facts are first; optional detail trimmed by count, never truncate a claim's metadata.
     */
    public static String compact(Context context, int maxClaims) {
        if (maxClaims < 0) throw new IllegalArgumentException("Budget");
        return "QUESTION: " + context.question() + "\nSCOPE: " + context.scope() + "\nKEY FACTS (" + Math.min(maxClaims, context.relevantFacts().size()) + "/" + context.relevantFacts().size() + "): " + context.relevantFacts().stream().limit(maxClaims).toList();
    }
}
