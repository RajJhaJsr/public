package com.learn.claimdesk.p09_evals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import com.learn.claimdesk.p09_evals.Evals.LabelledExtraction;

/**
 * Calibration: does "confidence 0.9" really mean right 9 times in 10? Compare stated confidence with measured
 * accuracy on LABELLED data, per segment, then choose where auto-accept ends and human review begins.
 * A model's confidence is a number it writes, not a probability anyone guaranteed.
 */
public final class Calibration {

    /** Confidence bands, high to low. */
    private static final double[][] BANDS = { { 0.95, 1.01 }, { 0.90, 0.95 }, { 0.85, 0.90 }, { 0.80, 0.85 }, { 0.0, 0.80 } };

    public record Bucket(String band, int count, double avgConfidence, double accuracy) {
    }

    /**
     * What we will automate for one document type. {@code threshold} is null when no confidence level reaches
     * the target; {@code automated} is false when the segment as a whole is not good enough to trust yet.
     */
    public record SegmentPolicy(String documentType, int count, double accuracy, Double threshold, boolean automated) {
    }

    public enum Route {
        AUTO_ACCEPT, HUMAN_REVIEW
    }

    private Calibration() {
    }

    public static double accuracy(List<LabelledExtraction> rows) {
        return rows.isEmpty() ? 0 : (double) rows.stream().filter(LabelledExtraction::correct).count() / rows.size();
    }

    /** Groups rows by document type, sorted by name. Report by segment: an overall number hides weak segments. */
    public static Map<String, List<LabelledExtraction>> bySegment(List<LabelledExtraction> rows) {
        Map<String, List<LabelledExtraction>> segments = new TreeMap<>();
        rows.forEach(r -> segments.computeIfAbsent(r.documentType(), k -> new ArrayList<>()).add(r));
        return segments;
    }

    /** Stated confidence vs real accuracy, per band. A calibrated model has accuracy close to avgConfidence. */
    public static List<Bucket> buckets(List<LabelledExtraction> rows) {
        List<Bucket> buckets = new ArrayList<>();
        for (double[] band : BANDS) {
            List<LabelledExtraction> in = rows.stream().filter(r -> r.confidence() >= band[0] && r.confidence() < band[1]).toList();
            double avg = in.stream().mapToDouble(LabelledExtraction::confidence).average().orElse(0);
            String label = band[0] == 0.0 ? "< 0.80" : String.format(Locale.ROOT, "%.2f-%.2f", band[0], Math.min(band[1], 1.0));
            buckets.add(new Bucket(label, in.size(), avg, accuracy(in)));
        }
        return buckets;
    }

    /**
     * The LOWEST confidence threshold at which the items at or above it reach the target accuracy. Lower threshold =
     * more automation, so we want the lowest one that is still safe. Null if even 0.99 does not reach it.
     */
    public static Double threshold(List<LabelledExtraction> rows, double target) {
        for (int hundredths = 70; hundredths <= 99; hundredths++) { // whole hundredths: no floating-point drift
            double t = hundredths / 100.0;
            List<LabelledExtraction> above = rows.stream().filter(r -> r.confidence() >= t).toList();
            if (!above.isEmpty() && accuracy(above) >= target) {
                return t;
            }
        }
        return null;
    }

    /**
     * One policy per segment. A segment is automated only if its overall accuracy reaches {@code minSegmentAccuracy}:
     * validate each segment before automating it, however good its top confidence band looks.
     */
    public static Map<String, SegmentPolicy> policies(List<LabelledExtraction> rows, double minSegmentAccuracy, double target) {
        Map<String, SegmentPolicy> policies = new LinkedHashMap<>();
        bySegment(rows).forEach((type, segment) -> {
            double acc = accuracy(segment);
            Double t = threshold(segment, target);
            policies.put(type, new SegmentPolicy(type, segment.size(), acc, t, acc >= minSegmentAccuracy && t != null));
        });
        return policies;
    }

    public static Route route(LabelledExtraction row, Map<String, SegmentPolicy> policies) {
        SegmentPolicy policy = policies.get(row.documentType());
        boolean auto = policy != null && policy.automated() && row.confidence() >= policy.threshold();
        return auto ? Route.AUTO_ACCEPT : Route.HUMAN_REVIEW;
    }
}
