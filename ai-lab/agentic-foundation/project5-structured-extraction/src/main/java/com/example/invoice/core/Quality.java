package com.example.invoice.core;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Field-level calibration with separate synthetic calibration and evaluation splits.
 */
public final class Quality {
    public record Observation(String documentId, String type, String field, String predicted, String truth,
                              double confidence, boolean ambiguous) {
        public Observation {
            if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1)
                throw new IllegalArgumentException("confidence outside [0,1]");
        }

        public boolean correct() {
            return Objects.equals(predicted, truth);
        }

        public String segment() {
            return type + "/" + field;
        }
    }

    public record Metric(int count, int correct, double averageConfidence) {
        public double accuracy() {
            return count == 0 ? 0 : (double) correct / count;
        }
    }

    public record Decision(String documentId, String route, String reason) {
    }

    public static Metric metric(List<Observation> rows) {
        return new Metric(rows.size(), (int) rows.stream().filter(Observation::correct).count(), rows.stream().mapToDouble(Observation::confidence).average().orElse(0));
    }

    public static Map<String, Metric> metrics(List<Observation> rows, Function<Observation, String> key) {
        Map<String, Metric> out = new TreeMap<>();
        rows.stream().collect(Collectors.groupingBy(key)).forEach((k, v) -> out.put(k, metric(v)));
        return out;
    }

    public static int bin(double c) {
        return Math.min(4, (int) (c * 5));
    }

    public record Calibrator(Map<String, Metric> buckets, int minCount) {
        public Calibrator {
            buckets = Map.copyOf(buckets);
            if (minCount < 1) throw new IllegalArgumentException("minCount");
        }

        public OptionalDouble score(Observation row) {
            var m = buckets.get(row.segment() + "/" + bin(row.confidence()));
            return m == null || m.count() < minCount ? OptionalDouble.empty() : OptionalDouble.of(m.accuracy());
        }
    }

    public static Calibrator fit(List<Observation> rows, int minCount) {
        return new Calibrator(metrics(rows, o -> o.segment() + "/" + bin(o.confidence())), minCount);
    }

    public static double brier(List<Observation> rows) {
        return rows.stream().mapToDouble(o -> Math.pow(o.confidence() - (o.correct() ? 1 : 0), 2)).average().orElse(Double.NaN);
    }

    public static double ece(List<Observation> rows) {
        if (rows.isEmpty()) return Double.NaN;
        return metrics(rows, o -> "" + bin(o.confidence())).values().stream().mapToDouble(m -> (double) m.count() / rows.size() * Math.abs(m.accuracy() - m.averageConfidence())).sum();
    }

    /**
     * Choose lowest threshold achieving empirical precision on calibration split, with minimum coverage.
     */
    public static OptionalDouble threshold(List<Observation> rows, double target, int minAccepted) {
        if (target <= 0 || target > 1 || minAccepted < 1)
            throw new IllegalArgumentException("invalid threshold criteria");
        for (double t : new double[]{0.5, 0.6, 0.7, 0.8, 0.85, 0.9, 0.95, 0.99}) {
            var accepted = rows.stream().filter(o -> !o.ambiguous() && o.confidence() >= t).toList();
            if (accepted.size() >= minAccepted && metric(accepted).accuracy() >= target) return OptionalDouble.of(t);
        }
        return OptionalDouble.empty();
    }

    public static Map<String, Double> thresholds(List<Observation> rows, double target, int minAccepted) {
        Map<String, Double> out = new TreeMap<>();
        rows.stream().collect(Collectors.groupingBy(Observation::segment)).forEach((k, v) -> threshold(v, target, minAccepted).ifPresent(t -> out.put(k, t)));
        return out;
    }

    public static List<Decision> route(List<Observation> rows, Calibrator calibration, Map<String, Double> thresholds, double target) {
        var grouped = rows.stream().collect(Collectors.groupingBy(Observation::documentId, TreeMap::new, Collectors.toList()));
        var result = new ArrayList<Decision>();
        grouped.forEach((id, fields) -> {
            String reason = "All observed fields pass segment gates";
            if (!fields.stream().map(Observation::field).collect(Collectors.toSet()).containsAll(Set.of("supplier", "total")))
                reason = "Missing required field prediction";
            else if (fields.stream().anyMatch(Observation::ambiguous)) reason = "Ambiguous source";
            else if (fields.stream().anyMatch(f -> !thresholds.containsKey(f.segment()) || f.confidence() < thresholds.get(f.segment()) || calibration.score(f).orElse(-1) < target || f.predicted() == null || f.predicted().isBlank()))
                reason = "Low confidence, missing field or uncalibrated segment";
            result.add(new Decision(id, reason.startsWith("All") ? "AUTO_ELIGIBLE" : "HUMAN_REVIEW", reason));
        });
        return result;
    }

    /**
     * Uniform random sample without replacement within each accepted-document stratum.
     */
    public static List<String> sample(Map<String, String> documentStrata, double fraction, long seed) {
        if (!(fraction > 0 && fraction <= 1)) throw new IllegalArgumentException("fraction must be (0,1]");
        Map<String, List<String>> groups = new TreeMap<>();
        documentStrata.forEach((id, s) -> groups.computeIfAbsent(s, k -> new ArrayList<>()).add(id));
        List<String> selected = new ArrayList<>();
        Random random = new Random(seed);
        groups.forEach((s, ids) -> {
            Collections.sort(ids);
            Collections.shuffle(ids, random);
            selected.addAll(ids.subList(0, (int) Math.ceil(ids.size() * fraction)));
        });
        return List.copyOf(selected);
    }

    /**
     * Weighted error estimate from stratified audit; only sampled truth enters numerator.
     */
    public static double weightedError(Map<String, String> population, Map<String, Boolean> auditedCorrect) {
        if (population.isEmpty()) return Double.NaN;
        Map<String, List<String>> groups = new TreeMap<>();
        population.forEach((id, s) -> groups.computeIfAbsent(s, k -> new ArrayList<>()).add(id));
        double error = 0;
        for (var ids : groups.values()) {
            var audited = ids.stream().filter(auditedCorrect::containsKey).toList();
            if (audited.isEmpty()) return Double.NaN;
            long wrong = audited.stream().filter(id -> !auditedCorrect.get(id)).count();
            error += (double) ids.size() / population.size() * wrong / audited.size();
        }
        return error;
    }

    public static List<Observation> synthetic(String split, int countPerType, long seed) {
        var random = new Random(seed);
        var rows = new ArrayList<Observation>();
        for (String type : List.of("STANDARD", "SCANNED", "CREDIT_NOTE"))
            for (int n = 0; n < countPerType; n++) {
                String id = split + "-" + type + "-" + n;
                boolean ambiguous = n % 23 == 0;
                for (String field : List.of("supplier", "total")) {
                    double confidence = n % 5 == 0 ? 0.65 : n % 5 == 1 ? 0.82 : 0.96;
                    double actual = type.equals("STANDARD") ? (confidence >= 0.9 ? 0.99 : 0.85) : type.equals("SCANNED") ? (confidence >= 0.9 ? 0.86 : 0.6) : (field.equals("total") ? 0.70 : 0.93);
                    String truth = field.equals("supplier") ? "Supplier-" + n : "" + (1000 + n);
                    String predicted = random.nextDouble() < actual ? truth : "WRONG";
                    rows.add(new Observation(id, type, field, predicted, truth, confidence, ambiguous));
                }
            }
        return List.copyOf(rows);
    }

    public static Map<String, String> acceptedStrata(List<Observation> rows, List<Decision> decisions) {
        var accepted = decisions.stream().filter(d -> d.route().equals("AUTO_ELIGIBLE")).map(Decision::documentId).collect(Collectors.toSet());
        Map<String, String> out = new TreeMap<>();
        rows.stream().filter(o -> accepted.contains(o.documentId())).forEach(o -> out.put(o.documentId(), o.type()));
        return out;
    }
}
