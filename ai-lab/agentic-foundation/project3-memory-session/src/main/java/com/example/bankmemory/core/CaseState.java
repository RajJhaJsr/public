package com.example.bankmemory.core;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * Exact facts are never reconstructed from a model summary. All values are immutable.
 */
public record CaseState(String id, String conversationId, String parentId, Map<String, Issue> issues) {
    public enum Step {LOOKUP, VALIDATE, REPORT, DONE}

    public record Facts(String orderId, BigDecimal amount, String currency, LocalDate transactionDate,
                        String status, String expectation, int sourceVersion, Instant observedAt) {
        public Facts {
            Objects.requireNonNull(orderId);
            Objects.requireNonNull(amount);
            Objects.requireNonNull(currency);
            Objects.requireNonNull(transactionDate);
            Objects.requireNonNull(status);
            Objects.requireNonNull(expectation);
            Objects.requireNonNull(observedAt);
            if (amount.signum() < 0 || sourceVersion < 1) throw new IllegalArgumentException("Invalid facts");
        }

        public String exactText() {
            return orderId + " | " + currency + " " + amount.toPlainString() + " | " + transactionDate + " | " + status
                    + " | expectation=" + expectation + " | source version=" + sourceVersion + " | observed=" + observedAt;
        }
    }

    public record Issue(String orderId, Step next, Facts facts, String report) {
        public Issue {
            Objects.requireNonNull(orderId);
            Objects.requireNonNull(next);
            Objects.requireNonNull(report);
            if ((next == Step.LOOKUP) != (facts == null))
                throw new IllegalArgumentException("Checkpoint/facts mismatch");
            if (facts != null && !orderId.equals(facts.orderId())) throw new IllegalArgumentException("Order mismatch");
            if ((next == Step.DONE) != !report.isBlank())
                throw new IllegalArgumentException("Checkpoint/report mismatch");
        }

        public static Issue newIssue(String id) {
            return new Issue(id, Step.LOOKUP, null, "");
        }
    }

    public CaseState {
        validateId(id);
        validateId(conversationId);
        if (!parentId.isEmpty()) validateId(parentId);
        issues = Collections.unmodifiableMap(new TreeMap<>(issues));
        if (issues.isEmpty() || issues.entrySet().stream().anyMatch(e -> !e.getKey().equals(e.getValue().orderId())))
            throw new IllegalArgumentException("Invalid issue map");
    }

    public static void validateId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,100}"))
            throw new IllegalArgumentException("Invalid identifier: " + id);
    }

    public static CaseState create(String id, String... orderIds) {
        Map<String, Issue> issues = new TreeMap<>();
        for (String order : orderIds) {
            validateId(order);
            issues.put(order, Issue.newIssue(order));
        }
        return new CaseState(id, newContext(), "", issues);
    }

    public static String newContext() {
        return "ctx-" + UUID.randomUUID();
    }

    public CaseState withIssue(Issue issue) {
        var copy = new TreeMap<>(issues);
        if (!copy.containsKey(issue.orderId())) throw new IllegalArgumentException("Unknown order");
        copy.put(issue.orderId(), issue);
        return new CaseState(id, conversationId, parentId, copy);
    }

    public CaseState fork(String child) {
        return new CaseState(child, newContext(), id, issues);
    }

    public CaseState freshContext() {
        return new CaseState(id, newContext(), parentId, issues);
    }

    public String factsBlock() {
        var text = new StringBuilder("CASE FACTS (trusted application snapshot; UNKNOWN means absent)\n");
        issues.values().forEach(i -> text.append(i.facts() == null ? i.orderId() + " | UNKNOWN" : i.facts().exactText()).append('\n'));
        return text.toString();
    }

    public boolean complete() {
        return issues.values().stream().allMatch(i -> i.next() == Step.DONE);
    }
}
