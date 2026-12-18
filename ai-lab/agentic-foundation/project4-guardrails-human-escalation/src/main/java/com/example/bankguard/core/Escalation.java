package com.example.bankguard.core;

import java.util.*;
import java.time.*;
import java.util.concurrent.*;

/**
 * Typed inputs represent host-validated intent/facts, not arbitrary model claims.
 */
public final class Escalation {
    public enum Intent {EXPLICIT_HUMAN, FRUSTRATED, ROUTINE}

    public enum Policy {KNOWN, GAP, EXCEPTION}

    public enum Action {ESCALATE, CLARIFY, OFFER_RESOLUTION, RESOLVE}

    public record Input(Intent intent, Policy policy, int matches, boolean meaningfulProgress) {
        public Input {
            if (matches < 0) throw new IllegalArgumentException("Negative match count");
        }
    }

    public static Action decide(Input in) {
        if (in.intent() == Intent.EXPLICIT_HUMAN || in.policy() != Policy.KNOWN) return Action.ESCALATE;
        if (in.matches() != 1) return Action.CLARIFY;
        if (!in.meaningfulProgress()) return Action.ESCALATE;
        return in.intent() == Intent.FRUSTRATED ? Action.OFFER_RESOLUTION : Action.RESOLVE;
    }

    public static final String FEW_SHOT = """
            Decide ESCALATE, CLARIFY, OFFER_RESOLUTION or RESOLVE.
            Example: 'I want a human now' -> ESCALATE; do not investigate first.
            Example: 'This is frustrating' with one match and known policy -> OFFER_RESOLUTION.
            Example: two customer matches -> CLARIFY; ask for another identifier.
            Example: competitor price-match not covered by policy -> ESCALATE.
            Never use sentiment or model confidence alone. Never choose a customer by guesswork.
            """;

    public static Map<String, Object> normalize(Map<String, Object> raw) {
        Object ts = raw.get("timestamp");
        Instant at = ts instanceof Number n ? Instant.ofEpochSecond(n.longValue()) : Instant.parse((String) ts);
        String status = switch (String.valueOf(raw.get("status"))) {
            case "1", "PENDING" -> "PENDING";
            case "2", "SETTLED" -> "SETTLED";
            default -> throw new IllegalArgumentException("Unknown status");
        };
        return Map.of("paymentId", Objects.requireNonNull(raw.get("paymentId")), "observedAt", at.toString(), "status", status);
    }

    /**
     * Read-only parallel investigation with immutable verified context, then explicit synthesis.
     */
    public static Map<String, String> investigate(String verifiedCustomer, Executor executor) {
        if (!"CUS-100".equals(verifiedCustomer)) throw new IllegalArgumentException("Demo customer not verified");
        var debit = CompletableFuture.supplyAsync(() -> "PAY-100: duplicate debit", executor);
        var fee = CompletableFuture.supplyAsync(() -> "FEE-200: fee policy unclear", executor);
        return Map.of("debit", debit.join(), "fee", fee.join(), "resolution", "Refund requires approval; escalate fee policy gap");
    }

    private Escalation() {
    }
}
