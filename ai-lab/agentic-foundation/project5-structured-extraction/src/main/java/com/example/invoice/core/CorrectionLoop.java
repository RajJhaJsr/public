package com.example.invoice.core;

import java.util.*;
import java.util.function.Function;

public final class CorrectionLoop {
    public record Request(String document, Invoice previous, List<Validation.Issue> errors, int attempt) {
    }

    public record Outcome(Invoice invoice, List<Validation.Issue> errors, int attempts, String status) {
    }

    public static Outcome run(String doc, Validation.Evidence evidence, int maxAttempts, Function<Request, Invoice> model) {
        if (maxAttempts < 1 || maxAttempts > 10) throw new IllegalArgumentException("maxAttempts must be 1..10");
        Invoice previous = null;
        List<Validation.Issue> errors = List.of();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                previous = model.apply(new Request(doc, previous, errors, attempt));
            } catch (RuntimeException ex) {
                return new Outcome(previous, List.of(new Validation.Issue("model", Validation.Kind.AMBIGUOUS, "Model/conversion failure: " + ex.getClass().getSimpleName(), "MODEL_FAILURE")), attempt, "HUMAN_REVIEW");
            }
            errors = Validation.check(previous, evidence);
            if (errors.isEmpty()) return new Outcome(previous, errors, attempt, "VALID");
            if (errors.stream().anyMatch(x -> x.kind() != Validation.Kind.CORRECTABLE))
                return new Outcome(previous, errors, attempt, "HUMAN_REVIEW");
        }
        return new Outcome(previous, errors, maxAttempts, "RETRY_EXHAUSTED");
    }
}
