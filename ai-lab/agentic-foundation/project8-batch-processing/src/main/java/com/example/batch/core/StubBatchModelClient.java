package com.example.batch.core;

import java.util.*;
import java.util.function.BiFunction;

import static com.example.batch.core.Domain.*;

/**
 * Deterministic virtual lifecycle: first poll processing, second poll ended. No actual wait.
 */
public final class StubBatchModelClient implements BatchModelClient {
    private final Map<String, Job> jobs = new HashMap<>();
    private final BiFunction<String, String, String> model;
    private int sequence;

    private static final class Job {
        final List<Request> requests;
        List<Result> results;
        int polls;
        boolean canceling;

        Job(List<Request> requests) {
            this.requests = requests;
        }
    }

    public StubBatchModelClient(BiFunction<String, String, String> model) {
        this.model = Objects.requireNonNull(model);
    }

    public StubBatchModelClient() {
        this(Fixtures::scripted);
    }

    @Override
    public synchronized Status submit(List<Request> requests) {
        String id = "stub-" + (++sequence);
        var j = new Job(validateRequests(requests));
        jobs.put(id, j);
        return status(id, j);
    }

    private Job job(String id) {
        var j = jobs.get(id);
        if (j == null) throw new IllegalArgumentException("Unknown batch");
        return j;
    }

    @Override
    public synchronized Status getStatus(String id) {
        var j = job(id);
        if (j.results == null && ++j.polls >= 2) {
            var rows = new ArrayList<Result>();
            for (var r : j.requests)
                rows.add(j.canceling ? failure(r, Outcome.CANCELED, null, "Batch canceled") : execute(r));
            Collections.reverse(rows);
            j.results = List.copyOf(rows);
        }
        return status(id, j);
    }

    @Override
    public synchronized List<Result> getResults(String id) {
        var j = job(id);
        if (j.results == null) throw new IllegalStateException("Batch not ended");
        return j.results;
    }

    @Override
    public synchronized Status cancel(String id) {
        var j = job(id);
        if (j.results == null) j.canceling = true;
        return status(id, j);
    }

    private Status status(String id, Job j) {
        if (j.results == null)
            return new Status(id, j.canceling ? Phase.CANCELING : Phase.IN_PROGRESS, new Counts(j.requests.size(), 0, 0, 0, 0));
        var c = j.results;
        return new Status(id, Phase.ENDED, new Counts(0, count(c, Outcome.SUCCEEDED), count(c, Outcome.ERRORED), count(c, Outcome.CANCELED), count(c, Outcome.EXPIRED)));
    }

    private int count(List<Result> rs, Outcome o) {
        return (int) rs.stream().filter(r -> r.outcome() == o).count();
    }

    private Result execute(Request r) {
        if (r.documentId().equals("invalid"))
            return failure(r, Outcome.ERRORED, ErrorKind.INVALID_REQUEST, "Invalid fixture request");
        if (r.documentId().equals("large") && r.document().length() > 200)
            return failure(r, Outcome.ERRORED, ErrorKind.CONTEXT_LIMIT, "Document exceeds fixture input limit");
        if (r.attempt() == 1) {
            switch (r.documentId()) {
                case "flaky":
                    return failure(r, Outcome.ERRORED, ErrorKind.TRANSIENT, "Temporary overload");
                case "expired":
                    return failure(r, Outcome.EXPIRED, null, "Processing window expired");
                case "cancel":
                    return failure(r, Outcome.CANCELED, null, "Request canceled");
            }
        }
        try {
            String value = model.apply(r.prompt(), r.document());
            return new Result(r.customId(), Outcome.SUCCEEDED, value, null, null, new Usage((r.document().length() + r.prompt().length() + 3) / 4, (value.length() + 3) / 4));
        } catch (RuntimeException e) {
            return failure(r, Outcome.ERRORED, ErrorKind.UNKNOWN, "Fixture model failed");
        }
    }

    private Result failure(Request r, Outcome o, ErrorKind k, String m) {
        return new Result(r.customId(), o, null, k, m, null);
    }
}
