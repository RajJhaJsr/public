package com.learn.claimdesk.p09_evals;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.learn.claimdesk.p09_evals.Evals.LabelledExtraction;

/**
 * Keeps measuring after go-live. Auto-accepted items are never looked at by anyone, so errors there stay invisible
 * unless a random sample is checked by people. STRATIFIED: sample every segment, so a small document type is not
 * missed by chance, and the sample shows new kinds of errors as well as the error rate.
 */
public final class Sampler {

    private Sampler() {
    }

    /**
     * Picks {@code rate} of each segment (at least {@code minPerSegment}, at most all of it), at random.
     * A fixed seed makes the sample repeatable in a test; production uses a fresh seed per batch.
     */
    public static List<LabelledExtraction> stratified(List<LabelledExtraction> autoAccepted, double rate,
            int minPerSegment, long seed) {
        Random random = new Random(seed);
        List<LabelledExtraction> sample = new ArrayList<>();
        for (Map.Entry<String, List<LabelledExtraction>> segment : Calibration.bySegment(autoAccepted).entrySet()) {
            List<LabelledExtraction> shuffled = new ArrayList<>(segment.getValue());
            Collections.shuffle(shuffled, random);
            int size = Math.min(shuffled.size(), Math.max(minPerSegment, (int) Math.ceil(rate * shuffled.size())));
            sample.addAll(shuffled.subList(0, size));
        }
        return sample;
    }
}
