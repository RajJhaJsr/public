package com.example.batch;

import com.example.batch.core.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.function.BiFunction;

import static com.example.batch.core.Domain.*;

public final class BatchLab {
    private final BiFunction<String, String, String> model;

    public BatchLab(BiFunction<String, String, String> model) {
        this.model = model;
    }

    private StubBatchModelClient client() {
        return new StubBatchModelClient(model);
    }

    private List<BatchWorkflow.Joined> completed(StubBatchModelClient c, List<Request> req) throws Exception {
        var s = c.submit(req);
        BatchWorkflow.await(c, s.id(), 4, Duration.ZERO);
        return BatchWorkflow.correlate(req, c.getResults(s.id()));
    }

    public void stage(int n) throws Exception {
        System.out.println("\n=== Stage 8." + n + " ===");
        var requests = Fixtures.mixed();
        var c = client();
        switch (n) {
            case 1 -> {
                System.out.println("Blocking PR: " + Planning.choose(true, 1));
                System.out.println("Latency-tolerant audit: " + Planning.choose(false, 30));
                System.out.println("Synchronous response: " + model.apply(Fixtures.REFINED, requests.getFirst().document()));
                var s = c.submit(requests);
                System.out.println("Asynchronous submission returns only status: " + s);
            }
            case 2 -> {
                var s = c.submit(requests);
                System.out.println(s);
                System.out.println(c.getStatus(s.id()));
                System.out.println(c.getStatus(s.id()));
                System.out.println("Results retrieved: " + c.getResults(s.id()).size());
                var canceled = c.submit(requests);
                System.out.println(c.cancel(canceled.id()));
                System.out.println(BatchWorkflow.await(c, canceled.id(), 3, Duration.ZERO));
            }
            case 3 -> {
                System.out.println("Provider port: " + BatchModelClient.class.getSimpleName());
                System.out.println(completed(c, requests).getFirst());
            }
            case 4 -> {
                System.out.println(c.submit(requests));
                try {
                    c.submit(List.of(requests.getFirst(), requests.getFirst()));
                } catch (IllegalArgumentException e) {
                    System.out.println("Rejected: " + e.getMessage());
                }
            }
            case 5 -> {
                var s = c.submit(requests);
                try {
                    BatchWorkflow.await(c, s.id(), 1, Duration.ZERO);
                } catch (IllegalStateException e) {
                    System.out.println(e.getMessage());
                }
                System.out.println("Resume polling same ID: " + BatchWorkflow.await(c, s.id(), 2, Duration.ZERO));
            }
            case 6 -> {
                var s = c.submit(requests);
                BatchWorkflow.await(c, s.id(), 3, Duration.ZERO);
                var raw = c.getResults(s.id());
                System.out.println("Provider order: " + raw.stream().map(Result::customId).toList());
                System.out.println("Correlated order: " + BatchWorkflow.correlate(requests, raw).stream().map(j -> j.request().customId()).toList());
            }
            case 7 ->
                    completed(c, requests).forEach(row -> System.out.println(row.request().customId() + " -> " + row.result().outcome() + " / " + row.result().errorKind()));
            case 8 -> {
                var plan = BatchWorkflow.retryPlan(completed(c, requests), 2);
                System.out.println("Retry manifest: " + plan.requests().stream().map(r -> r.customId() + " (" + r.documentId() + ")").toList());
                System.out.println("Manual review: " + plan.manualReview());
                var retry = completed(c, plan.requests());
                retry.forEach(r -> System.out.println(r.request().documentId() + " -> " + r.result().outcome() + " / " + r.result().text()));
                System.out.println("Remaining manual: " + BatchWorkflow.retryPlan(retry, 2).manualReview() + "; chunk reconciliation still required");
            }
            case 9 -> {
                System.out.println("30h internal target, 24h window, 2h overhead: maximum submission interval " + Planning.maxSubmissionInterval(30, 24, 2) + "h (conditional, not a guarantee)");
                System.out.println("18h target: " + Planning.choose(false, 18));
            }
            case 10 -> {
                var cost = Planning.cost(new Usage(2_000_000, 500_000), new Usage(200_000, 50_000), new BigDecimal("3"), new BigDecimal("15"));
                System.out.println("Illustrative USD, not live pricing: " + cost);
                System.out.println("Illustrative 1000 docs: synchronous at 2 docs/s = 500 seconds; batch at 20 docs/s effective = 50 seconds plus queue delay; no provider throughput promise");
            }
            case 11 -> {
                var cal = Fixtures.calibration();
                var test = Fixtures.holdout();
                System.out.println("Calibration baseline: " + Planning.evaluate(cal, Fixtures.BASELINE, model));
                System.out.println("Calibration refined: " + Planning.evaluate(cal, Fixtures.REFINED, model));
                String selected = Planning.selectPrompt(cal, model);
                System.out.println("Held-out selected prompt: " + Planning.evaluate(test, selected, model));
                var batch = test.stream().map(s -> new Request(s.id() + "-a1", s.id(), s.document(), selected, 1, 64)).toList();
                System.out.println("Selected prompt used in batch: " + completed(c, batch));
            }
            default -> throw new IllegalArgumentException("Stage 8.1 through 8.11");
        }
    }

    public static void main(String[] args) throws Exception {
        var lab = new BatchLab(Fixtures::scripted);
        for (int i = 1; i <= 11; i++) lab.stage(i);
    }
}
