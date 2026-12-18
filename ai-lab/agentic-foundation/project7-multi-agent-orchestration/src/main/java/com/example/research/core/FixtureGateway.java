package com.example.research.core;

import static com.example.research.core.Domain.*;

import java.time.LocalDate;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Local business tools: synthetic read-only financial evidence, bounded retry, partial failures.
 */
public final class FixtureGateway {
    private final Scenario scenario;
    private final ConcurrentHashMap<String, AtomicInteger> attempts = new ConcurrentHashMap<>();

    public FixtureGateway(Scenario scenario) {
        this.scenario = scenario;
    }

    public int attempts(String id) {
        return attempts.getOrDefault(id, new AtomicInteger()).get();
    }

    public Result fetch(Task task, String tool, Topic requestedTopic) {
        Registry.require(task.role(), tool);
        if (task.role() == Role.SYNTHESIS || requestedTopic != task.topic())
            throw new SecurityException("Tool scope violation");
        for (int i = 1; i <= 2; i++) {
            attempts.computeIfAbsent(task.id(), k -> new AtomicInteger()).incrementAndGet();
            if (Thread.currentThread().isInterrupted())
                return Result.error(task, List.of(), failure(task, Category.TIMEOUT, false, "INTERRUPTED", i));
            boolean primary = task.role() != Role.ALTERNATIVE && task.topic() == Topic.RISK;
            if (primary && scenario == Scenario.DENIED)
                return Result.error(task, List.of(), failure(task, Category.PERMISSION, false, "ACCESS_DENIED", i));
            if (primary && scenario == Scenario.TIMEOUT) {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return Result.error(task, List.of(), failure(task, Category.TIMEOUT, false, "INTERRUPTED", i));
                }
            }
            if (primary && (scenario == Scenario.OUTAGE || (scenario == Scenario.RECOVERABLE && i == 1))) {
                if (i < 2) continue;
                return Result.error(task, task.role() == Role.ANALYSIS ? List.of(claim(task, "risk-partial", "exposure subtotal", "8", "USDm", "2026-Q3", "Provisional subtotal", "risk-partial")) : List.of(), failure(task, Category.TRANSIENT, true, "UPSTREAM_UNAVAILABLE", i));
            }
            if (task.topic() == Topic.RISK && scenario == Scenario.EMPTY) return Result.of(task, List.of());
            return Result.of(task, evidence(task));
        }
        throw new IllegalStateException("unreachable");
    }

    private Failure failure(Task t, Category c, boolean retry, String code, int n) {
        return new Failure(c, retry, code, "Fixture " + code, t.query(), n, retry || c == Category.TIMEOUT ? "Use alternate approved source" : "Do not retry without new authorization/input");
    }

    private List<Claim> evidence(Task t) {
        return switch (t.topic()) {
            case REVENUE ->
                    t.role() == Role.SEARCH ? List.of(claim(t, "rev-current-a", "revenue", "125", "USDm", "2026-Q3", "Reported consolidated revenue", "release"), claim(t, "rev-old", "revenue", "110", "USDm", "2026-Q2", "Prior quarter", "archive")) : List.of(claim(t, "rev-current-b", "revenue", "123", "USDm", "2026-Q3", "Independent estimate; scope not fully reconciled", "analyst"));
            case RISK ->
                    List.of(claim(t, "risk-final", "exposure", "10", "USDm", "2026-Q3", "Reported total exposure", t.role() == Role.ALTERNATIVE ? "backup" : "risk-register"));
            case LIQUIDITY ->
                    List.of(claim(t, "liquid", "cash", "40", "USDm", "2026-Q3", "Unrestricted cash", "cash-report"));
        };
    }

    private Claim claim(Task t, String id, String metric, String value, String unit, String period, String characterization, String doc) {
        LocalDate collected = period.endsWith("Q2") ? LocalDate.of(2026, 6, 30) : LocalDate.of(2026, 9, 30);
        String excerpt = metric + " = " + value + " " + unit + " for " + period + "; " + characterization;
        var s = new Source(doc, "https://example.invalid/fixtures/" + doc, doc + " (synthetic)", 1, excerpt, collected.plusDays(15), collected, characterization);
        return new Claim(id, t.topic(), metric, new BigDecimal(value), unit, period, characterization, List.of(s));
    }

    /**
     * Synthesis has only a narrow cross-role verification capability, not arbitrary URL loading.
     */
    public static Optional<Claim> verifyFact(Definition def, String claimId, List<Claim> supplied) {
        Registry.require(def.role(), "verify_fact");
        return supplied.stream().filter(c -> c.id().equals(claimId)).findFirst();
    }
}
