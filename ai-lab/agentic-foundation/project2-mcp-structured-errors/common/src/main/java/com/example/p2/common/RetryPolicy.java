package com.example.p2.common;

import java.util.*;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * Only for read-only/idempotent operations; maxAttempts includes the first call.
 */
public record RetryPolicy(int maxAttempts, Duration baseDelay) {
    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration delay) throws InterruptedException;
    }

    public record Attempt(int number, ToolResult result) {
    }

    public record Outcome(ToolResult result, List<Attempt> attempts, boolean exhausted) {
        public Outcome {
            attempts = List.copyOf(attempts);
        }
    }

    public RetryPolicy {
        if (maxAttempts < 1 || maxAttempts > 10 || baseDelay.isNegative() || baseDelay.compareTo(Duration.ofSeconds(5)) > 0)
            throw new IllegalArgumentException("Invalid retry budget");
    }

    public Outcome execute(Supplier<ToolResult> call, Sleeper sleeper) {
        var attempts = new ArrayList<Attempt>();
        for (int i = 1; i <= maxAttempts; i++) {
            var result = Objects.requireNonNull(call.get());
            attempts.add(new Attempt(i, result));
            if (!result.isError() || !result.error().isRetryable()) return new Outcome(result, attempts, false);
            if (i == maxAttempts) return new Outcome(result, attempts, true);
            try {
                sleeper.sleep(baseDelay.multipliedBy(1L << Math.min(i - 1, 3)));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return new Outcome(ToolResult.failure(ToolResult.Category.ACCESS, false, "INTERRUPTED", "Lookup interrupted."), attempts, false);
            }
        }
        throw new IllegalStateException("Unreachable");
    }
}
