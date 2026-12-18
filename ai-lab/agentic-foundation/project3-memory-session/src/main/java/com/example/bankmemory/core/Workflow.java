package com.example.bankmemory.core;

import java.io.IOException;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;

import static com.example.bankmemory.core.CaseState.*;

/**
 * Checkpoints are committed AFTER successful read-only steps. Retry of an uncommitted step is safe.
 */
public final class Workflow {
    private final CheckpointStore store;
    private final MockBank bank;
    private final Clock clock;
    private final Duration ttl;

    public Workflow(CheckpointStore store, MockBank bank, Clock clock, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) throw new IllegalArgumentException("TTL must be positive");
        this.store = store;
        this.bank = bank;
        this.clock = clock;
        this.ttl = ttl;
    }

    public CaseState refresh(CaseState state, Consumer<String> trace) throws IOException {
        var next = state;
        boolean stale = false;
        for (var i : state.issues().values())
            if (i.facts() != null && (i.facts().sourceVersion() != bank.version(i.orderId()) || !clock.instant().isBefore(i.facts().observedAt().plus(ttl)))) {
                trace.accept("INVALIDATE " + i.orderId() + " (revision or TTL changed)");
                next = next.withIssue(Issue.newIssue(i.orderId()));
                stale = true;
            }
        if (stale) {
            next = next.freshContext();
            store.save(next);
            trace.accept("FRESH CONTEXT " + next.conversationId());
        }
        return next;
    }

    public CaseState run(String id, int budget, Consumer<String> trace) throws IOException {
        if (budget < 0) throw new IllegalArgumentException("negative budget");
        var state = refresh(store.load(id), trace);
        int done = 0;
        while (!state.complete() && done < budget) {
            var issue = state.issues().values().stream().filter(i -> i.next() != Step.DONE).findFirst().orElseThrow();
            var f = issue.facts();
            var next = switch (issue.next()) {
                case LOOKUP -> new Issue(issue.orderId(), Step.VALIDATE, bank.lookup(issue.orderId()), "");
                case VALIDATE -> {
                    if (!"INR".equals(f.currency()) || !Set.of("PENDING", "SETTLED", "REFUNDED").contains(f.status()))
                        throw new IllegalStateException("Invalid bank data");
                    yield new Issue(issue.orderId(), Step.REPORT, f, "");
                }
                case REPORT -> new Issue(issue.orderId(), Step.DONE, f, "Verified snapshot: " + f.exactText());
                case DONE -> throw new IllegalStateException();
            };
            state = state.withIssue(next);
            store.save(state);
            done++;
            trace.accept("COMMITTED " + issue.orderId() + " " + issue.next() + " -> " + next.next());
        }
        trace.accept(state.complete() ? "COMPLETE" : "PAUSED at checkpoint");
        return state;
    }

    public CaseState fork(String parent, String child) throws IOException {
        var branch = store.load(parent).fork(child);
        store.create(branch);
        return branch;
    }
}
