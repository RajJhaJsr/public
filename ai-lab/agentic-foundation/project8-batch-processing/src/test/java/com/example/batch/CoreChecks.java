package com.example.batch;

import com.example.batch.core.*;

import static com.example.batch.core.Domain.*;

import java.util.*;
import java.time.Duration;
import java.math.BigDecimal;

public final class CoreChecks {
    private static int checks;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
        System.out.println("PASS " + message);
    }

    interface Action {
        void run() throws Exception;
    }

    static void rejects(Action a, String message) throws Exception {
        try {
            a.run();
        } catch (IllegalArgumentException | IllegalStateException e) {
            check(true, message);
            return;
        }
        throw new AssertionError("Expected rejection: " + message);
    }

    public static void main(String[] args) throws Exception {
        checks = 0;
        var c = new StubBatchModelClient();
        var req = Fixtures.mixed();
        var s = c.submit(req);
        check(s.phase() == Phase.IN_PROGRESS, "submit returns processing");
        check(s.counts().processing() == 6, "all initially pending");
        rejects(() -> c.getResults(s.id()), "cannot read unfinished results");
        rejects(() -> c.submit(List.of(req.getFirst(), req.getFirst())), "duplicate ID rejected");
        rejects(() -> c.submit(List.of()), "empty submission rejected");
        rejects(() -> c.getStatus("missing"), "unknown batch rejected");
        rejects(() -> BatchWorkflow.await(c, s.id(), 1, Duration.ZERO), "poll budget exhausted");
        var end = BatchWorkflow.await(c, s.id(), 2, Duration.ZERO);
        check(end.phase() == Phase.ENDED, "resume same batch");
        check(end.counts().total() == 6, "counts conserved");
        check(end.counts().succeeded() == 1, "one initial success");
        check(end.counts().errored() == 3, "three errors");
        check(end.counts().canceled() == 1, "one canceled");
        check(end.counts().expired() == 1, "one expired");
        var raw = c.getResults(s.id());
        check(!raw.getFirst().customId().equals(req.getFirst().customId()), "out of order results");
        var joined = BatchWorkflow.correlate(req, raw);
        check(joined.getFirst().request().customId().equals(joined.getFirst().result().customId()), "join by ID");
        check(joined.getFirst().result().text().equals("12.50"), "correct fixture text");
        rejects(() -> BatchWorkflow.correlate(req, raw.subList(0, 5)), "missing result rejected");
        var dup = new ArrayList<>(raw);
        dup.add(raw.getFirst());
        rejects(() -> BatchWorkflow.correlate(req, dup), "duplicate result rejected");
        var unknown = new ArrayList<>(raw);
        unknown.add(new Result("other", Outcome.EXPIRED, null, null, null, null));
        rejects(() -> BatchWorkflow.correlate(req, unknown), "unknown result rejected");
        var plan = BatchWorkflow.retryPlan(joined, 2);
        check(plan.requests().size() == 4, "only four retry requests including two chunks");
        check(plan.requests().stream().noneMatch(r -> Set.of("ok", "invalid", "cancel").contains(r.documentId())), "success invalid canceled excluded");
        check(plan.requests().stream().allMatch(r -> r.attempt() == 2), "attempt increments");
        check(plan.requests().stream().map(Request::customId).distinct().count() == 4, "new unique IDs");
        var large = plan.requests().stream().filter(r -> r.documentId().equals("large")).toList();
        check(large.get(0).document().concat(large.get(1).document()).equals(req.get(4).document()), "chunking preserves full source");
        check(plan.manualReview().containsKey("large-a1"), "chunk reconciliation required");
        check(plan.manualReview().containsKey("invalid-a1"), "invalid routed to manual");
        check(plan.manualReview().containsKey("cancel-a1"), "canceled not auto retried");
        var retry = c.submit(plan.requests());
        BatchWorkflow.await(c, retry.id(), 2, Duration.ZERO);
        var retryRows = BatchWorkflow.correlate(plan.requests(), c.getResults(retry.id()));
        check(retryRows.stream().allMatch(r -> r.result().outcome() == Outcome.SUCCEEDED), "retry batch succeeds");
        check(BatchWorkflow.retryPlan(joined, 1).requests().isEmpty(), "attempt cap enforced");
        var canceled = c.submit(req);
        check(c.cancel(canceled.id()).phase() == Phase.CANCELING, "cancel asynchronous");
        check(BatchWorkflow.await(c, canceled.id(), 2, Duration.ZERO).counts().canceled() == 6, "cancel terminal counts");
        check(c.cancel(canceled.id()).phase() == Phase.ENDED, "cancel ended no-op");
        check(Planning.choose(true, 30) == Planning.Mode.SYNCHRONOUS, "blocking chooses sync");
        check(Planning.choose(false, 18) == Planning.Mode.SYNCHRONOUS, "short target chooses sync");
        check(Planning.choose(false, 30) == Planning.Mode.BATCH, "offline batch eligible");
        check(Planning.maxSubmissionInterval(30, 24, 2) == 4, "submission interval four hours");
        check(Planning.maxSubmissionInterval(20, 24, 2) == 0, "infeasible interval");
        var cost = Planning.cost(new Usage(2_000_000, 500_000), new Usage(200_000, 50_000), new BigDecimal("3"), new BigDecimal("15"));
        check(cost.sync().compareTo(new BigDecimal("13.5")) == 0, "sync cost");
        check(cost.batch().compareTo(new BigDecimal("6.75")) == 0, "50 percent batch cost");
        check(cost.batchWithRetries().compareTo(new BigDecimal("7.425")) == 0, "retry costs included");
        check(Planning.evaluate(Fixtures.calibration(), Fixtures.BASELINE, Fixtures::scripted).correct() == 1, "baseline calibration score");
        check(Planning.evaluate(Fixtures.calibration(), Fixtures.REFINED, Fixtures::scripted).correct() == 4, "refined score");
        check(Planning.selectPrompt(Fixtures.calibration(), Fixtures::scripted).equals(Fixtures.REFINED), "prompt selected on calibration");
        check(Planning.evaluate(Fixtures.holdout(), Fixtures.REFINED, Fixtures::scripted).correct() == 4, "held-out fixture evaluation");
        rejects(() -> new Request("bad id", "x", "x", "x", 1, 1), "invalid custom ID");
        rejects(() -> new Usage(-1, 0), "negative token count");
        rejects(() -> BatchWorkflow.await(c, s.id(), 0, Duration.ZERO), "invalid poll budget");
        System.out.println("ALL " + checks + " CHECKS PASSED");
    }
}
