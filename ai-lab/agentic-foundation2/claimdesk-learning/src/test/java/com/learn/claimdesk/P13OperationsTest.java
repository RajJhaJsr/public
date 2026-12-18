package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.observation.ChatModelMeterObservationHandler;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;

import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.FaultInjector.Fault;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p13_operations.ClaimOpsRun;
import com.learn.claimdesk.p13_operations.ClaimOpsRun.Config;
import com.learn.claimdesk.p13_operations.ClaimOpsRun.Outcome;
import com.learn.claimdesk.p13_operations.ClaimOpsRun.Status;
import com.learn.claimdesk.p13_operations.CostMeter;
import com.learn.claimdesk.p13_operations.MockBatchClient;
import com.learn.claimdesk.p13_operations.OvernightExtraction;
import com.learn.claimdesk.p13_operations.OvernightExtraction.Doc;
import com.learn.claimdesk.p13_operations.OvernightExtraction.Report;
import com.learn.claimdesk.p13_operations.OvernightExtraction.Round;
import com.learn.claimdesk.p13_operations.P13Script;
import com.learn.claimdesk.p13_operations.ResilientChatModel;
import com.learn.claimdesk.p13_operations.ResilientChatModel.Attempt;
import com.learn.claimdesk.p13_operations.TraceTreePrinter;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;

/**
 * P13 - Production operations. Run alone: mvn test -Dtest=P13*
 * Good breakpoints: TraceTreePrinter.onStart (who is whose parent), CostMeter.onStop (tokens -> money),
 * CostMeter.BudgetGuard.adviseCall (the stop), ResilientChatModel.withRetries (retry vs fallback),
 * OvernightExtraction.run (custom_id matching and the resubmit list).
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P13OperationsTest {

    private static final List<String> CLAIMS = Fixtures.claims().stream().map(c -> c.claimId()).toList();

    /** One "deployment": the mock provider behind the resilience wrapper, and every observation handler. */
    record Ops(ObservationRegistry registry, SimpleMeterRegistry meters, TraceTreePrinter trace, CostMeter cost,
            FaultInjector faults, ResilientChatModel model) {

        static Ops create(boolean simulateCaching) {
            SimpleMeterRegistry meters = new SimpleMeterRegistry();
            ObservationRegistry registry = ObservationRegistry.create();
            TraceTreePrinter trace = new TraceTreePrinter();
            CostMeter cost = new CostMeter(meters, simulateCaching);
            registry.observationConfig()
                    .observationHandler(trace)
                    .observationHandler(cost)
                    .observationHandler(new ChatModelMeterObservationHandler(meters)) // Spring AI: token counters
                    .observationHandler(new DefaultMeterObservationHandler(meters)); // Micrometer: a timer per name
            FaultInjector faults = new FaultInjector();
            ResilientChatModel model = new ResilientChatModel(new MockChatModel(P13Script.NAME, P13Script.rules()),
                    faults, registry, ResilientChatModel.Policy.defaults());
            return new Ops(registry, meters, trace, cost, faults, model);
        }

        ClaimOpsRun run(Config config) {
            return new ClaimOpsRun(model, registry, cost, config);
        }
    }

    @Test
    void stage1_observationsPrintedAsATraceTree() {
        Ops ops = Ops.create(false);
        ClaimOpsRun desk = ops.run(Config.DEFAULT);

        Outcome low = desk.process("CLM-1004");
        Outcome high = desk.process("CLM-1010");

        System.out.println("=== Stage 1: one trace per claim, coordinator + 4 agents (2 in parallel) ===");
        ops.trace().print();
        low.results().forEach(r -> System.out.println("  CLM-1004 " + r.agent() + " [" + r.model() + "]: " + r.text()));
        high.results().forEach(r -> System.out.println("  CLM-1010 " + r.agent() + " [" + r.model() + "]: " + r.text()));

        // Two claims, two trees: the parallel agents on virtual threads did NOT start trees of their own.
        assertThat(ops.trace().roots()).isEqualTo(2);
        assertThat(ops.trace().count("claimdesk.agent")).isEqualTo(8);
        // Per claim: triage 1 + coverage 2 (tool call, answer) + history 3 (two lookups, answer) + assessor 1.
        assertThat(ops.trace().count("gen_ai.client.operation")).isEqualTo(14);
        assertThat(ops.trace().count("spring.ai.tool")).isEqualTo(6);
        assertThat(ops.trace().lines()).anyMatch(l -> l.contains("agent=coverage") && l.contains("virtual thread"));
        // The tier router: cheap triage, and the triage verdict picked the assessor's model.
        assertThat(low.results().getLast().model()).isEqualTo("mock-sonnet");
        assertThat(high.results().getLast().model()).isEqualTo("mock-opus");
        assertThat(high.results().getLast().text()).contains("investigator");
    }

    @Test
    void stage2_costMetricsAndTheBudgetGuard() {
        Ops ops = Ops.create(false);
        ClaimOpsRun desk = ops.run(Config.DEFAULT);
        CLAIMS.forEach(desk::process);

        System.out.println("=== Stage 2a: metrics after 10 claims ===");
        for (Counter c : ops.meters().find("gen_ai.client.token.usage").counters()) {
            System.out.printf(Locale.ROOT, "  tokens  %-14s %-7s %,8.0f%n", c.getId().getTag("gen_ai.request.model"),
                    c.getId().getTag("gen_ai.token.type"), c.count());
        }
        for (Counter c : ops.meters().find("claimdesk.llm.cost.usd").counters()) {
            System.out.printf(Locale.ROOT, "  cost    %-14s %-9s $%.5f%n", c.getId().getTag("model"), c.getId().getTag("agent"), c.count());
        }
        Timer latency = ops.meters().find("gen_ai.client.operation").timer();
        System.out.printf(Locale.ROOT, "  latency gen_ai.client.operation: %d calls, max %.1f ms%n", latency.count(),
                latency.max(TimeUnit.MILLISECONDS));
        ops.cost().byClaim().forEach((claim, usd) -> System.out.printf(Locale.ROOT, "  per claim %s $%.5f%n", claim, usd));

        double clm1010 = ops.cost().spentOn("CLM-1010");
        assertThat(ops.cost().byClaim()).hasSize(10);
        assertThat(clm1010).isGreaterThan(ops.cost().spentOn("CLM-1004")); // HIGH claims use the strong assessor
        // The claim id is NOT a metric tag: one time series per claim would grow without limit.
        assertThat(ops.meters().find("claimdesk.llm.cost.usd").counters()).allMatch(c -> c.getId().getTag("claim") == null);

        System.out.println("=== Stage 2b: the same desk with a budget of $0.01 per claim ===");
        Ops guarded = Ops.create(false);
        double limit = 0.01;
        ClaimOpsRun budgeted = guarded.run(new Config(true, true, limit));
        Outcome routine = budgeted.process("CLM-1004");
        Outcome stopped = budgeted.process("CLM-1010");
        for (Outcome o : List.of(routine, stopped)) {
            o.results().forEach(r -> System.out.println("  " + o.claimId() + " " + r.agent() + ": " + (r.stopped() ? "STOPPED" : r.text())));
            System.out.printf(Locale.ROOT, "  %s status %s, spent $%.5f of $%.5f%n", o.claimId(), o.status(), o.costUsd(), limit);
        }

        assertThat(routine.status()).isEqualTo(Status.DONE);
        assertThat(stopped.status()).isEqualTo(Status.STOPPED_OVER_BUDGET);
        assertThat(stopped.results().getLast().agent()).isEqualTo("assessor"); // stopped before the expensive call
        assertThat(stopped.costUsd()).isLessThanOrEqualTo(limit); // checked BEFORE each call, so never over
    }

    @Test
    void stage3_retriesBackoffTimeoutAndFallback() {
        Ops ops = Ops.create(false);
        ClaimOpsRun desk = ops.run(Config.DEFAULT);

        System.out.println("=== Stage 3a: 429 then 529 on the triage model, then it recovers ===");
        ops.faults().failNext("model-api/mock-haiku", Fault.RATE_LIMITED_429, Fault.OVERLOADED_529);
        assertThat(desk.process("CLM-1004").status()).isEqualTo(Status.DONE);

        System.out.println("=== Stage 3b: the model hangs; we stop waiting after 500 ms ===");
        ops.faults().failNext("model-api/mock-haiku", Fault.TIMEOUT);
        long start = System.nanoTime();
        assertThat(desk.process("CLM-1003").status()).isEqualTo(Status.DONE);
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println("  CLM-1003 done in " + ms + " ms (the hung call would have taken 10 s)");

        System.out.println("=== Stage 3c: the triage model is down; fall back to another model ===");
        ops.faults().failAlways("model-api/mock-haiku", Fault.OVERLOADED_529);
        Outcome fallback = desk.process("CLM-1007");

        List<String> lines = ops.trace().lines();
        int from = lines.indexOf(lines.stream().filter(l -> l.contains("claim=CLM-1007")).findFirst().orElseThrow());
        lines.subList(from, from + 12).forEach(l -> System.out.println("  " + l));
        System.out.println("  attempts:");
        ops.model().attempts().stream().filter(a -> !a.outcome().equals("OK") || a.number() > 1)
                .forEach(a -> System.out.println("    " + a));
        double errors = ops.meters().find("claimdesk.llm.errors").counters().stream().mapToDouble(Counter::count).sum();
        System.out.println("  claimdesk.llm.errors = " + errors);

        List<Attempt> retries = ops.model().attempts().stream().filter(a -> a.backoffMs() > 0).toList();
        assertThat(retries.get(0).backoffMs()).isBetween(10L, 20L); // ~20 ms base, half of it random
        assertThat(retries.get(1).backoffMs()).isBetween(20L, 40L); // doubled
        assertThat(ms).isLessThan(5_000);
        assertThat(fallback.status()).isEqualTo(Status.DONE);
        assertThat(ops.model().attempts()).anyMatch(a -> a.model().equals("mock-sonnet") && a.outcome().equals("OK"));
        // 2 + 1 + 12: triage and history's 3 calls each try the dead model 3 times. A circuit breaker would stop that.
        assertThat(errors).isEqualTo(15);
        assertThat(ops.model().attempts()).filteredOn(a -> a.outcome().endsWith("GIVE UP")).hasSize(4); // 4 fallbacks
        assertThat(ops.trace().lines()).anyMatch(l -> l.contains("ERROR TransientModelException"));
    }

    @Test
    void stage4_batchRunCustomIdsPartialFailuresAndResubmits() {
        MockChatModel provider = new MockChatModel(P13Script.NAME, P13Script.rules());
        FaultInjector faults = new FaultInjector();
        MockBatchClient batch = new MockBatchClient(provider, faults);
        List<Doc> docs = new ArrayList<>(Fixtures.documentTexts().stream().map(d -> new Doc(d.documentId(), d.text())).toList());
        docs.add(new Doc("DOC-9001", longInvoice()));

        System.out.println("=== Stage 4a: try the prompt on a sample, through the normal API ===");
        List<String> vague = new OvernightExtraction(batch, provider, OvernightExtraction.PROMPT_V0).sampleProblems(docs.subList(0, 3));
        List<String> precise = new OvernightExtraction(batch, provider, OvernightExtraction.PROMPT_V1).sampleProblems(docs.subList(0, 3));
        vague.forEach(p -> System.out.println("  v0 problem: " + p));
        System.out.println("  v1 problems: " + precise.size());
        assertThat(vague).hasSize(3);
        assertThat(precise).isEmpty();

        System.out.println("=== Stage 4b: batch all " + docs.size() + " documents ===");
        faults.failNext("batch/DOC-5004", Fault.OVERLOADED_529);
        faults.failNext("batch/DOC-5007", Fault.TIMEOUT);
        Report report = new OvernightExtraction(batch, provider, OvernightExtraction.PROMPT_V1).run(docs, 3);
        for (Round r : report.rounds()) {
            System.out.println("  round " + r.number() + " " + r.batchId() + ": sent " + r.sent().size() + ", results in order "
                    + r.succeeded() + ", failed " + r.failed());
        }
        report.results().values().forEach(e -> System.out.println("  " + e));
        System.out.printf(Locale.ROOT, "  batch cost $%.5f vs normal API $%.5f%n", batch.cost(), batch.fullPriceCost());

        Round first = report.rounds().getFirst();
        assertThat(first.failed()).containsOnlyKeys("DOC-5004", "DOC-5007", "DOC-9001");
        assertThat(first.failed().get("DOC-5007")).startsWith("expired");
        assertThat(first.succeeded()).isNotEqualTo(first.succeeded().stream().sorted().toList()); // any order
        assertThat(report.rounds().get(1).sent()).containsExactlyInAnyOrder("DOC-5004", "DOC-5007", "DOC-9001#1", "DOC-9001#2");
        assertThat(batch.requestsSent()).isEqualTo(11 + 4); // only failures went again, not all 11
        assertThat(report.results()).hasSize(11);
        assertThat(report.results().get("DOC-9001").type()).isEqualTo("INVOICE");
        assertThat(report.results().get("DOC-9001").total()).isEqualTo("3,000.00");
        assertThat(report.results().get("DOC-5003").total()).isEqualTo("534.60");
        assertThat(batch.cost()).isEqualTo(batch.fullPriceCost() * MockBatchClient.BATCH_DISCOUNT);

        // A tool loop needs your code between model calls; a batch request has no "between".
        Prompt withTools = new Prompt(new UserMessage("Status of CLM-1001?"),
                ToolCallingChatOptions.builder().toolCallbacks(ToolCallbacks.from(new ClaimTools())).build());
        assertThatThrownBy(() -> batch.create(List.of(new MockBatchClient.Request("chat-1", withTools))))
                .hasMessageContaining("Use the normal API");
    }

    @Test
    void stage5_costReportCachingAndTieringVsBaseline() {
        record Row(String label, double usd, long cachedTokens) {}
        List<Row> rows = new ArrayList<>();
        for (var c : Map.of(
                "1 baseline: strongest model, no cache", new Object[] { false, true, false },
                "2 model tiering", new Object[] { true, true, false },
                "3 caching, stable prefix first", new Object[] { false, true, true },
                "4 caching, claim id first (bug)", new Object[] { false, false, true },
                "5 tiering + caching", new Object[] { true, true, true }).entrySet()) {
            Ops ops = Ops.create((boolean) c.getValue()[2]);
            ClaimOpsRun desk = ops.run(new Config((boolean) c.getValue()[0], (boolean) c.getValue()[1], null));
            CLAIMS.forEach(desk::process);
            rows.add(new Row(c.getKey(), ops.cost().total(),
                    ops.cost().ledger().stream().mapToLong(CostMeter.Charge::cachedTokens).sum()));
        }
        rows.sort((a, b) -> a.label().compareTo(b.label()));
        double baseline = rows.getFirst().usd();

        System.out.println("=== Stage 5: 10 claims, 4 agents each (cache prices are a SIMULATION) ===");
        System.out.println("  run                                      total      per claim  vs baseline  cache reads");
        rows.forEach(r -> System.out.printf(Locale.ROOT, "  %-38s $%.5f  $%.5f   %4.0f%%   %,8d tok%n",
                r.label(), r.usd(), r.usd() / CLAIMS.size(), 100 * r.usd() / baseline, r.cachedTokens()));

        assertThat(rows.get(1).usd()).isLessThan(baseline * 0.7); // tiering: the cheap model does most calls
        assertThat(rows.get(2).usd()).isLessThan(baseline);
        assertThat(rows.get(2).cachedTokens()).isPositive();
        // Claim id first: only the repeat inside one tool loop hits; across claims every prefix starts differently.
        assertThat(rows.get(3).cachedTokens()).isLessThan(rows.get(2).cachedTokens() / 2);
        assertThat(rows.get(3).usd()).isGreaterThan(rows.get(2).usd() * 1.5);
        assertThat(rows.get(4).usd()).isLessThan(rows.get(1).usd());
    }

    /** An invoice too long for one batch request: the total is on the last line, so only the second half has it. */
    private static String longInvoice() {
        StringBuilder sb = new StringBuilder("DryRight Restoration - INVOICE DR-5521 (long-stay drying)\nCustomer: H. Patel\n");
        for (int day = 1; day <= 250; day++) {
            sb.append(String.format(Locale.ROOT, "Day %03d dehumidifier and fan hire, moisture readings ...... 12.00%n", day));
        }
        return sb.append("TOTAL DUE (GBP) ...... 3,000.00\n").toString();
    }
}
