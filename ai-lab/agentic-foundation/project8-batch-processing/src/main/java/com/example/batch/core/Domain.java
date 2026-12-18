package com.example.batch.core;

import java.util.*;

public final class Domain {
    private Domain() {
    }

    public enum Phase {IN_PROGRESS, CANCELING, ENDED}

    public enum Outcome {SUCCEEDED, ERRORED, CANCELED, EXPIRED}

    public enum ErrorKind {TRANSIENT, INVALID_REQUEST, CONTEXT_LIMIT, UNKNOWN}

    public record Request(String customId, String documentId, String document, String prompt, int attempt,
                          int maxTokens) {
        public Request {
            if (customId == null || !customId.matches("[A-Za-z0-9_-]{1,64}"))
                throw new IllegalArgumentException("Invalid custom_id");
            if (documentId == null || documentId.isBlank() || document == null || document.isBlank() || prompt == null || prompt.isBlank() || attempt < 1 || maxTokens < 1)
                throw new IllegalArgumentException("Invalid request");
        }
    }

    public record Usage(long inputTokens, long outputTokens) {
        public Usage {
            if (inputTokens < 0 || outputTokens < 0) throw new IllegalArgumentException("Negative usage");
        }
    }

    public record Result(String customId, Outcome outcome, String text, ErrorKind errorKind, String message,
                         Usage usage) {
        public Result {
            Objects.requireNonNull(customId);
            Objects.requireNonNull(outcome);
            if (outcome == Outcome.SUCCEEDED && (text == null || usage == null || errorKind != null))
                throw new IllegalArgumentException("Invalid success");
            if (outcome == Outcome.ERRORED && errorKind == null)
                throw new IllegalArgumentException("Error category required");
            if (outcome != Outcome.SUCCEEDED && (text != null || usage != null))
                throw new IllegalArgumentException("Unexpected output");
        }
    }

    public record Counts(int processing, int succeeded, int errored, int canceled, int expired) {
        public Counts {
            if (Math.min(Math.min(processing, succeeded), Math.min(errored, Math.min(canceled, expired))) < 0)
                throw new IllegalArgumentException("Negative counts");
        }

        public int total() {
            return processing + succeeded + errored + canceled + expired;
        }
    }

    public record Status(String id, Phase phase, Counts counts) {
        public Status {
            Objects.requireNonNull(id);
            Objects.requireNonNull(phase);
            Objects.requireNonNull(counts);
            if (phase == Phase.ENDED && counts.processing() != 0)
                throw new IllegalArgumentException("Ended with processing requests");
        }
    }

    public static List<Request> validateRequests(List<Request> requests) {
        var copy = List.copyOf(requests);
        if (copy.isEmpty() || copy.size() > 100_000)
            throw new IllegalArgumentException("Batch request count outside supported range");
        var ids = new HashSet<String>();
        for (var r : copy)
            if (!ids.add(r.customId())) throw new IllegalArgumentException("Duplicate custom_id: " + r.customId());
        return copy;
    }
}
