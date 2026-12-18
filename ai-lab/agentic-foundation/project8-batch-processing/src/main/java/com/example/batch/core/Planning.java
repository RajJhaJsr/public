package com.example.batch.core;

import java.math.*;
import java.util.*;
import java.util.function.BiFunction;

import static com.example.batch.core.Domain.*;

public final class Planning {
    private Planning() {
    }

    public enum Mode {SYNCHRONOUS, BATCH}

    public static Mode choose(boolean blocking, long deadlineHours) {
        if (deadlineHours < 0) throw new IllegalArgumentException("Negative deadline");
        return blocking || deadlineHours < 24 ? Mode.SYNCHRONOUS : Mode.BATCH;
    }

    /**
     * Conditional worst-case completion budget; not a provider SLA.
     */
    public static long maxSubmissionInterval(long slaHours, long providerWindow, long overheadHours) {
        if (slaHours < 0 || providerWindow < 0 || overheadHours < 0)
            throw new IllegalArgumentException("Negative hours");
        return Math.max(0, slaHours - providerWindow - overheadHours);
    }

    public record Cost(BigDecimal sync, BigDecimal batch, BigDecimal batchWithRetries) {
    }

    public static Cost cost(Usage original, Usage retries, BigDecimal inputPerMillion, BigDecimal outputPerMillion) {
        if (inputPerMillion.signum() < 0 || outputPerMillion.signum() < 0)
            throw new IllegalArgumentException("Negative pricing");
        var s = price(original, inputPerMillion, outputPerMillion);
        var b = s.multiply(new BigDecimal("0.5"));
        return new Cost(s, b, b.add(price(retries, inputPerMillion, outputPerMillion).multiply(new BigDecimal("0.5"))));
    }

    private static BigDecimal price(Usage u, BigDecimal in, BigDecimal out) {
        return in.multiply(BigDecimal.valueOf(u.inputTokens())).add(out.multiply(BigDecimal.valueOf(u.outputTokens()))).movePointLeft(6);
    }

    public record Quality(int correct, int total) {
        public double accuracy() {
            return total == 0 ? 0 : (double) correct / total;
        }
    }

    public static Quality evaluate(List<Fixtures.Sample> samples, String prompt, BiFunction<String, String, String> model) {
        int correct = 0;
        for (var s : samples) if (s.expected().equals(model.apply(prompt, s.document()))) correct++;
        return new Quality(correct, samples.size());
    }

    public static String selectPrompt(List<Fixtures.Sample> samples, BiFunction<String, String, String> model) {
        if (samples.isEmpty()) throw new IllegalArgumentException("Empty calibration");
        return evaluate(samples, Fixtures.REFINED, model).correct() > evaluate(samples, Fixtures.BASELINE, model).correct() ? Fixtures.REFINED : Fixtures.BASELINE;
    }
}
