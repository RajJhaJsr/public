package com.example.research.core;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static com.example.research.core.Domain.*;
import static com.example.research.core.Ports.*;

/**
 * Hub only: workers receive task-scoped context, never other workers' references or shared chat.
 */
public final class Coordinator {
    private final Planner planner;
    private final Worker worker;
    private final Duration deadline;
    private final int maxTasks, maxRounds;

    public Coordinator(Planner planner, Worker worker, Duration deadline, int maxTasks, int maxRounds) {
        if (deadline.isNegative() || deadline.isZero() || maxTasks < 1 || maxRounds < 1)
            throw new IllegalArgumentException("Budget");
        this.planner = planner;
        this.worker = worker;
        this.deadline = deadline;
        this.maxTasks = maxTasks;
        this.maxRounds = maxRounds;
    }

    public Snapshot run(Request request) {
        return resume(new Snapshot(UUID.randomUUID().toString(), null, request, List.of()));
    }

    public Snapshot resume(Snapshot snapshot) {
        Request r = snapshot.request();
        var gateway = new FixtureGateway(r.scenario());
        for (int round = 0; round < maxRounds; round++) {
            var proposed = snapshot.results().isEmpty() ? planner.initial(r) : planner.refine(r, snapshot.results());
            var existing = snapshot.results();
            var ids = new HashSet<String>();
            var lanes = new HashSet<String>();
            for (var x : existing) {
                ids.add(x.task().id());
                lanes.add(lane(x.task()));
            }
            var admitted = new ArrayList<Task>();
            for (var t : proposed) {
                if (!r.topics().contains(t.topic()) || t.role() == Role.SYNTHESIS)
                    throw new SecurityException("Invalid delegation scope");
                if (!ids.add(t.id()) || !lanes.add(lane(t))) continue;
                if (existing.size() + admitted.size() >= maxTasks) break;
                admitted.add(t);
            }
            if (admitted.isEmpty()) break;
            snapshot = snapshot.append(dispatch(r, admitted, Synthesis.claims(existing), gateway));
            // Verify coverage after each batch. The planner can fill gaps, not silently claim completeness.
            Synthesis.report(r, snapshot.results());
        }
        return snapshot;
    }

    private String lane(Task t) {
        return t.role() + ":" + t.topic();
    }

    public List<Result> dispatch(Request r, List<Task> tasks, List<Claim> facts, FixtureGateway gateway) {
        // invokeAll enforces a common batch deadline (not N serial waits). Workers must honor interruption.
        var executor = Executors.newFixedThreadPool(Math.min(4, Math.max(1, tasks.size())));
        try {
            var calls = tasks.stream().<Callable<Result>>map(t -> () -> {
                if (!r.topics().contains(t.topic()) || t.role() == Role.SYNTHESIS)
                    throw new SecurityException("Invalid delegation scope");
                var result = worker.run(Registry.get(t.role()), t, Context.forTask(r, t, facts), gateway);
                if (!result.task().equals(t)) throw new IllegalStateException("Mismatched task result");
                return result;
            }).toList();
            var futures = executor.invokeAll(calls, deadline.toNanos(), TimeUnit.NANOSECONDS);
            var results = new ArrayList<Result>();
            for (int i = 0; i < tasks.size(); i++) {
                Task t = tasks.get(i);
                Future<Result> f = futures.get(i);
                try {
                    results.add(f.get());
                } catch (CancellationException e) {
                    results.add(failure(t, Category.TIMEOUT, "BATCH_DEADLINE", true, gateway.attempts(t.id())));
                } catch (ExecutionException e) {
                    boolean forbidden = e.getCause() instanceof SecurityException;
                    results.add(failure(t, forbidden ? Category.PERMISSION : Category.INTERNAL, forbidden ? "SCOPE_DENIED" : "WORKER_FAILED", false, gateway.attempts(t.id())));
                }
            }
            return List.copyOf(results);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Coordinator interrupted", e);
        } finally {
            executor.shutdownNow();
        }
    }

    private Result failure(Task t, Category c, String code, boolean retry, int attempts) {
        return Result.error(t, List.of(), new Failure(c, retry, code, "Worker did not return a valid result", t.query(), Math.max(1, attempts), retry ? "Delegate to alternate approved source" : "Manual investigation"));
    }
}
