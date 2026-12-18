package com.learn.claimdesk.p11_reliability;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.learn.claimdesk.p11_reliability.Results.Finding;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * The coordinator's final step: turn subagent results into one report a person can trust. Four rules:
 * <ul>
 * <li>Every finding keeps its source (record id, system, date).</li>
 * <li>Two sources with different values for the same fact are NOT merged. Different dates = the value changed over
 * time (both true, the latest is current). Same date = a real contradiction: both are shown, a person decides.</li>
 * <li>Coverage is part of the answer: what was checked, what was not, and why.</li>
 * <li>Layout follows content: prose for the narrative, a table for amounts, lists for technical points.</li>
 * </ul>
 */
public final class ReportBuilder {

    public enum Kind { CHANGE_OVER_TIME, CONTESTED }

    public record Conflict(String subject, String attribute, Kind kind, List<Finding> values) {
    }

    public record Report(String text, List<Finding> invoiceFindings, List<Finding> facts, List<Conflict> conflicts,
            int checked, int inScope, List<String> coverage) {
    }

    private static final Pattern CLAIM = Pattern.compile("CLM-(\\d{4})");

    private ReportBuilder() {
    }

    public static Report build(List<SubagentResult> scans, List<SubagentResult> shopChecks) {
        List<Finding> invoices = scans.stream().flatMap(r -> r.findings().stream()).toList();
        // Line up the shop facts: same subject + attribute from different sources.
        Map<String, List<Finding>> byFact = new LinkedHashMap<>();
        shopChecks.forEach(r -> r.findings().forEach(f ->
                byFact.computeIfAbsent(f.subject() + " / " + f.attribute(), k -> new ArrayList<>()).add(f)));
        List<Finding> facts = new ArrayList<>();
        List<Conflict> conflicts = new ArrayList<>();
        for (List<Finding> values : byFact.values()) {
            Finding first = values.get(0);
            if (values.stream().map(Finding::value).distinct().count() == 1) {
                facts.add(first); // the sources agree
            }
            else {
                // The coordinator's decision rule: dates tell a change apart from a contradiction.
                boolean sameDate = values.stream().map(f -> f.source().date()).distinct().count() < values.size();
                List<Finding> sorted = values.stream().sorted(Comparator.comparing(f -> f.source().date())).toList();
                conflicts.add(new Conflict(first.subject(), first.attribute(),
                        sameDate ? Kind.CONTESTED : Kind.CHANGE_OVER_TIME, sorted));
            }
        }
        int checked = scans.stream().mapToInt(SubagentResult::itemsChecked).sum();
        int inScope = scans.stream().mapToInt(SubagentResult::itemsInScope).sum();
        List<String> coverage = coverage(scans, invoices);
        String text = render(invoices, facts, conflicts, checked, inScope, coverage);
        return new Report(text, invoices, facts, conflicts, checked, inScope, coverage);
    }

    /** One line per batch, then what the gaps mean for the findings. */
    private static List<String> coverage(List<SubagentResult> scans, List<Finding> invoices) {
        List<String> lines = new ArrayList<>();
        List<int[]> gaps = new ArrayList<>();
        for (SubagentResult r : scans) {
            String line = r.scope() + ": " + r.itemsChecked() + "/" + r.itemsInScope() + " checked, " + r.status();
            if (r.error() != null) {
                line += " - not covered " + r.error().notCovered() + " (" + r.error().failureType() + " at "
                        + r.error().source() + ", " + String.join(", ", r.error().attempted()) + "); alternatives: "
                        + String.join(" ", r.error().alternatives());
                gaps.add(range(r.error().notCovered()));
            }
            else if (r.findings().isEmpty()) {
                line += ", nothing found"; // a real answer: we looked at every claim
            }
            lines.add(line);
        }
        if (!gaps.isEmpty()) {
            lines.add("Finding counts are LOWER BOUNDS: the claims not covered were not scanned at all.");
        }
        // A finding that points INTO a gap: its partner exists, but nobody has checked the partner's own record.
        for (Finding f : invoices) {
            Matcher m = CLAIM.matcher(f.value());
            while (m.find()) {
                int n = Integer.parseInt(m.group(1));
                if (gaps.stream().anyMatch(g -> n >= g[0] && n <= g[1])) {
                    lines.add(f.subject() + " " + f.attribute() + " points to " + m.group() + ", which is in the "
                            + "unscanned range: its own record has not been checked.");
                }
            }
        }
        return lines;
    }

    private static String render(List<Finding> invoices, List<Finding> facts, List<Conflict> conflicts, int checked,
            int inScope, List<String> coverage) {
        StringBuilder out = new StringBuilder("ARCHIVE SCAN - repair-shop invoice patterns\n\n");
        // Prose for the narrative: what we did and what it means, in a few sentences.
        Map<String, Long> perShop = new LinkedHashMap<>();
        invoices.forEach(f -> perShop.merge(f.shop(), 1L, Long::sum));
        String top = perShop.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("-");
        out.append(String.format(Locale.ROOT, "We scanned %d of %d archived claims (%.0f%%) and found %d suspicious "
                + "invoices, %d of them from %s.", checked, inScope, 100.0 * checked / inScope, invoices.size(),
                perShop.getOrDefault(top, 0L), top));
        if (checked < inScope) {
            out.append(" Some claims could not be read, so these numbers are lower bounds (see Coverage).");
        }
        if (conflicts.stream().anyMatch(c -> c.kind() == Kind.CONTESTED)) {
            out.append(" The registers disagree on one fact; both values are shown under Contested.");
        }
        out.append("\n\nESTABLISHED - suspicious invoices (each cites its record)\n");
        // A table for amounts: people compare numbers down a column.
        out.append(String.format("| %-9s | %-18s | %-20s | %10s | %-40s |%n", "claim", "pattern", "shop", "amount", "source"));
        for (Finding f : invoices) {
            out.append(String.format(Locale.ROOT, "| %-9s | %-18s | %-20s | %,10.2f | %-40s |%n", f.subject(),
                    f.attribute(), f.shop(), f.amount(), f.source()));
        }
        out.append("\nESTABLISHED - facts\n");
        facts.forEach(f -> out.append("- ").append(f).append('\n'));
        for (Conflict c : conflicts) {
            if (c.kind() == Kind.CHANGE_OVER_TIME) {
                Finding latest = c.values().get(c.values().size() - 1);
                out.append("- ").append(c.subject()).append(' ').append(c.attribute()).append(" CHANGED OVER TIME "
                        + "(not a contradiction); current: ").append(latest.value()).append('\n');
                c.values().forEach(v -> out.append("    ").append(v.value()).append(" as of ").append(v.source()).append('\n'));
            }
        }
        out.append("\nCONTESTED - sources disagree on the same date; a person decides\n");
        for (Conflict c : conflicts) {
            if (c.kind() == Kind.CONTESTED) {
                out.append("- ").append(c.subject()).append(' ').append(c.attribute()).append(":\n");
                c.values().forEach(v -> out.append("    \"").append(v.value()).append("\" ").append(v.source()).append('\n'));
            }
        }
        // A list for technical points.
        out.append("\nCOVERAGE\n");
        coverage.forEach(line -> out.append("- ").append(line).append('\n'));
        return out.toString();
    }

    /** "CLM-5351..CLM-5400" -> {5351, 5400} */
    private static int[] range(String claimRange) {
        Matcher m = CLAIM.matcher(claimRange);
        m.find();
        int from = Integer.parseInt(m.group(1));
        m.find();
        return new int[] { from, Integer.parseInt(m.group(1)) };
    }
}
