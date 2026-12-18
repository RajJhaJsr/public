package com.example.batch.core;

import java.util.*;
import java.time.*;

import static com.example.batch.core.Domain.*;

public final class BatchWorkflow {
    private BatchWorkflow() {
    }

    public record Joined(Request request, Result result) {
    }

    public record RetryPlan(List<Request> requests, Map<String, String> manualReview) {
        public RetryPlan {
            requests = List.copyOf(requests);
            manualReview = Map.copyOf(manualReview);
        }
    }

    public static Status await(BatchModelClient client, String id, int maxPolls, Duration interval) throws Exception {
        if (maxPolls < 1 || interval.isNegative()) throw new IllegalArgumentException("Invalid polling budget");
        for (int i = 0; i < maxPolls; i++) {
            Status s = client.getStatus(id);
            if (!s.id().equals(id)) throw new IllegalStateException("Wrong batch ID");
            if (s.phase() == Phase.ENDED)
                return s;
            if (i + 1 < maxPolls) Thread.sleep(interval.toMillis());
        }
        throw new IllegalStateException("Polling budget exhausted; retain batch ID and resume polling, do not resubmit");
    }

    public static List<Joined> correlate(List<Request> manifest, List<Result> results) {
        var expected = new LinkedHashMap<String, Request>();
        for (var r : validateRequests(manifest)) expected.put(r.customId(), r);
        var actual = new HashMap<String, Result>();
        for (var r : results) {
            if (!expected.containsKey(r.customId()))
                throw new IllegalArgumentException("Unknown result ID: " + r.customId());
            if (actual.putIfAbsent(r.customId(), r) != null)
                throw new IllegalArgumentException("Duplicate result ID: " + r.customId());
        }
        if (actual.size() != expected.size())
            throw new IllegalArgumentException("Missing results; retrieve again before retrying");
        return expected.values().stream().map(r -> new Joined(r, actual.get(r.customId()))).toList();
    }

    public static RetryPlan retryPlan(List<Joined> rows, int maxAttempts) {
        if (maxAttempts < 1) throw new IllegalArgumentException("Invalid retry budget");
        var retries = new ArrayList<Request>();
        var manual = new LinkedHashMap<String, String>();
        for (var row : rows) {
            var r = row.request();
            var result = row.result();
            if (result.outcome() == Outcome.SUCCEEDED) continue;
            if (r.attempt() >= maxAttempts) {
                manual.put(r.customId(), "Attempt budget exhausted");
                continue;
            }
            if (result.outcome() == Outcome.EXPIRED || (result.outcome() == Outcome.ERRORED && result.errorKind() == ErrorKind.TRANSIENT)) {
                retries.add(new Request(nextId(r), r.documentId(), r.document(), r.prompt(), r.attempt() + 1, r.maxTokens()));
            } else if (result.outcome() == Outcome.ERRORED && result.errorKind() == ErrorKind.CONTEXT_LIMIT) {
                // Preserve text; split on line boundaries; partial outputs need reconciliation.
                int cut = r.document().lastIndexOf('\n', r.document().length() / 2);
                if (cut < 1)
                    cut = r.document().offsetByCodePoints(0, r.document().codePointCount(0, r.document().length()) / 2);
                if (cut < 1 || cut >= r.document().length()) {
                    manual.put(r.customId(), "Cannot split safely");
                    continue;
                }
                var parts = List.of(r.document().substring(0, cut), r.document().substring(cut));
                if (parts.stream().anyMatch(String::isBlank)) {
                    manual.put(r.customId(), "Cannot split safely");
                    continue;
                }
                for (int i = 0; i < parts.size(); i++)
                    retries.add(new Request(nextId(r) + "-p" + (i + 1), r.documentId(), parts.get(i), r.prompt(), r.attempt() + 1, r.maxTokens()));
                manual.put(r.customId(), "Reconcile chunk outputs before accepting the document");
            } else manual.put(r.customId(), "No automatic retry: " + result.outcome() + " / " + result.errorKind());
        }
        if (!retries.isEmpty()) validateRequests(retries);
        return new RetryPlan(retries, manual);
    }

    private static String nextId(Request r) {
        return UUID.nameUUIDFromBytes(r.customId().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString() + "-a" + (r.attempt() + 1);
    }
}
