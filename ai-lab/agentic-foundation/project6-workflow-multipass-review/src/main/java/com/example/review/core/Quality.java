package com.example.review.core;

import java.util.*;

import static com.example.review.core.Domain.*;

/**
 * Fixture-labeled precision/recall and dismissal pattern tracking; not real-model calibration.
 */
public final class Quality {
    private Quality() {
    }

    public record Metrics(int tp, int fp, int fn, double precision, double recall) {
    }

    public static Set<String> truth() {
        return Set.of("F-QUOTE", "F-NET", "F-RENEWAL", "F-OUTCOME", "F-BUDGET");
    }

    public static Metrics metrics(Collection<Finding> findings, Set<String> truth) {
        var ids = new HashSet<String>();
        findings.forEach(f -> ids.add(f.id()));
        int tp = (int) ids.stream().filter(truth::contains).count();
        int fp = ids.size() - tp, fn = truth.size() - tp;
        return new Metrics(tp, fp, fn, ids.isEmpty() ? Double.NaN : (double) tp / ids.size(), truth.isEmpty() ? Double.NaN : (double) tp / truth.size());
    }

    public static Map<String, Long> dismissalPatterns(Report report) {
        var counts = new TreeMap<String, Long>();
        report.reviews().stream().filter(r -> r.route() == ReviewRoute.DISMISSED).forEach(r -> counts.merge(r.finding().detectedPattern(), 1L, Long::sum));
        return counts;
    }
}
