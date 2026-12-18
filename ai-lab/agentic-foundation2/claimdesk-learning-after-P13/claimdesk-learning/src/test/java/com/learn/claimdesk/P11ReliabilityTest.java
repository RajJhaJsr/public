package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.FaultInjector.Fault;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.Tokens;
import com.learn.claimdesk.p05_context.CaseFacts;
import com.learn.claimdesk.p05_context.ClaimSessions;
import com.learn.claimdesk.p11_reliability.ArchiveScan;
import com.learn.claimdesk.p11_reliability.ArchiveScan.Outcome;
import com.learn.claimdesk.p11_reliability.ArchiveScan.SimulatedCrash;
import com.learn.claimdesk.p11_reliability.InvoiceArchive;
import com.learn.claimdesk.p11_reliability.NaiveScans;
import com.learn.claimdesk.p11_reliability.P11Script;
import com.learn.claimdesk.p11_reliability.ReportBuilder.Conflict;
import com.learn.claimdesk.p11_reliability.ReportBuilder.Kind;
import com.learn.claimdesk.p11_reliability.ResilientSubagent;
import com.learn.claimdesk.p11_reliability.Results;
import com.learn.claimdesk.p11_reliability.Results.Finding;
import com.learn.claimdesk.p11_reliability.Results.Status;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;
import com.learn.claimdesk.p11_reliability.RunManifest;
import com.learn.claimdesk.p11_reliability.RunManifest.State;

/**
 * P11 - Multi-agent reliability and long runs. Run alone: mvn test -Dtest=P11*
 * Good breakpoints: ResilientSubagent.RetryingTool.call (local retry), P11Script.partialReport (the structured error),
 * ReportBuilder.build (change vs contradiction), ArchiveScan.summarisePhase1 (scratchpad re-read),
 * ArchiveScan.runItem and RunManifest.done (what survives a crash). Files land in target/p11/stageN/.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P11ReliabilityTest {

    private static final String B4_PAGE3 = "invoices-db/B4/page-3";
    private static final Duration BACKOFF = Duration.ofMillis(10);

    @Test
    void stage1_localRetry_structuredErrors_emptyVsFailed_antiPatterns() {
        banner("STAGE 1a - a timeout and a 429 on page 2: retried INSIDE the subagent; the coordinator sees nothing");
        FaultInjector faults = new FaultInjector().failNext("invoices-db/B1/page-2", Fault.TIMEOUT, Fault.RATE_LIMITED_429);
        ResilientSubagent sub = subagent(new MockChatModel(P11Script.NAME, P11Script.rules(), new AgentTracer()), faults);
        SubagentResult b1 = sub.scanBatch("B1");
        System.out.println("  RESULT " + b1.oneLine());
        b1.findings().forEach(f -> System.out.println("    " + f));
        assertThat(b1.status()).isEqualTo(Status.COMPLETE);
        assertThat(b1.itemsChecked()).isEqualTo(100);
        assertThat(b1.findings()).extracting(Finding::subject).containsExactly("CLM-5042", "CLM-5075");
        assertThat(sub.retryLog()).hasSize(2);

        banner("STAGE 1b - B4's page 3 is down: retries run out -> partial results + a structured error");
        ResilientSubagent down = subagent(quietModel(new AgentTracer(false)), new FaultInjector().failAlways(B4_PAGE3, Fault.TIMEOUT));
        SubagentResult b4 = down.scanBatch("B4");
        System.out.println("  RESULT " + b4.oneLine());
        System.out.println("  error.attempted    " + b4.error().attempted());
        System.out.println("  error.alternatives " + b4.error().alternatives());
        assertThat(b4.status()).isEqualTo(Status.PARTIAL);
        assertThat(b4.itemsChecked()).isEqualTo(50);
        assertThat(b4.findings()).extracting(Finding::subject).containsExactly("CLM-5317", "CLM-5340");
        assertThat(b4.error().failureType()).isEqualTo("SOURCE_UNAVAILABLE");
        assertThat(b4.error().attempted()).hasSize(ResilientSubagent.MAX_ATTEMPTS);
        assertThat(b4.error().notCovered()).isEqualTo("CLM-5351..CLM-5400");

        banner("STAGE 1c - empty vs failed: both have zero findings; only the counts tell them apart");
        SubagentResult empty = subagent(quietModel(new AgentTracer(false)), new FaultInjector()).scanBatch("B5");
        SubagentResult failed = subagent(quietModel(new AgentTracer(false)),
                new FaultInjector().failAlways("invoices-db/B5/page-1", Fault.OVERLOADED_529)).scanBatch("B5");
        System.out.println("  nothing found: " + empty.oneLine());
        System.out.println("  failed:        " + failed.oneLine());
        assertThat(empty.findings()).isEmpty();
        assertThat(failed.findings()).isEmpty();
        assertThat(empty.status()).isEqualTo(Status.COMPLETE);
        assertThat(failed.status()).isEqualTo(Status.FAILED);

        banner("STAGE 1d - ANTI-PATTERN 1: one timeout, no retry, error swallowed -> an empty 'success'");
        ResilientSubagent hiding = subagent(quietModel(new AgentTracer(false)),
                new FaultInjector().failNext("invoices-db/B1/page-2", Fault.TIMEOUT));
        SubagentResult hidden = NaiveScans.scanBatchHidingErrors(hiding, "B1");
        System.out.println("  hiding errors: " + hidden.oneLine() + "   <- the truth (1a) was 2 findings");
        assertThat(hidden.status()).isEqualTo(Status.COMPLETE);
        assertThat(hidden.findings()).isEmpty();
        // Same shape as the honest "nothing found" of 1c: nobody downstream can tell them apart.
        assertThat(List.of(hidden.itemsChecked(), hidden.findings().size(), hidden.error() == null))
                .isEqualTo(List.of(empty.itemsChecked(), empty.findings().size(), empty.error() == null));

        banner("STAGE 1e - ANTI-PATTERN 2: one failed source stops the whole scan; finished work is thrown away");
        AgentTracer wasted = new AgentTracer(false);
        ResilientSubagent allOrNothing = subagent(quietModel(wasted), new FaultInjector().failAlways(B4_PAGE3, Fault.TIMEOUT));
        assertThatThrownBy(() -> NaiveScans.scanAllOrNothing(allOrNothing)).hasMessageContaining("B4 failed");
        System.out.println("  scan aborted after " + wasted.calls().size() + " model calls; the results of B1, B2, B3, "
                + "B5 and B4's first 50 claims are gone. Stage 2 keeps them and reports the gap instead.");
        assertThat(wasted.calls()).hasSize(24); // 4 complete batches x 5 calls + B4's 4
    }

    @Test
    void stage2_coverageNotesInTheReport() {
        banner("STAGE 2 - keep going: 4 complete batches + B4 partial, and the report says exactly what is missing");
        FaultInjector faults = new FaultInjector().failAlways(B4_PAGE3, Fault.TIMEOUT);
        Outcome out = new ArchiveScan(subagent(quietModel(new AgentTracer(false)), faults), workDir("stage2")).run();
        out.scans().forEach(r -> System.out.println("  " + r.oneLine()));
        System.out.println("\n  COVERAGE (from the report)");
        out.report().coverage().forEach(line -> System.out.println("  - " + line));
        assertThat(out.scans()).extracting(SubagentResult::status).containsExactly(Status.COMPLETE, Status.COMPLETE,
                Status.COMPLETE, Status.PARTIAL, Status.COMPLETE);
        assertThat(out.report().checked()).isEqualTo(450);
        assertThat(out.report().invoiceFindings()).hasSize(7); // the truth is 11: four sit in the unscanned range
        assertThat(out.report().coverage()).anyMatch(l -> l.startsWith("B5") && l.endsWith("nothing found"))
                .anyMatch(l -> l.contains("not covered CLM-5351..CLM-5400"))
                .anyMatch(l -> l.contains("LOWER BOUNDS"))
                .anyMatch(l -> l.startsWith("CLM-5133") && l.contains("points to CLM-5388"));
        assertThat(out.report().text()).contains("450 of 500", "lower bounds");
    }

    @Test
    void stage3_provenance_conflicts_layout() {
        banner("STAGE 3a - the full report: prose, a table for amounts, established vs contested, coverage list");
        Outcome out = new ArchiveScan(subagent(quietModel(new AgentTracer(false)), new FaultInjector()), workDir("stage3")).run();
        System.out.println(out.report().text());
        assertThat(out.report().invoiceFindings()).hasSize(11)
                .allMatch(f -> f.source().system().equals("invoices-db") && f.source().date() != null);
        assertThat(out.report().text()).contains("We scanned 500 of 500", "| claim ", "\nCOVERAGE\n- ");

        banner("STAGE 3b - two registers, two kinds of disagreement: the DATES tell them apart");
        Map<String, Conflict> conflicts = new LinkedHashMap<>();
        out.report().conflicts().forEach(c -> conflicts.put(c.attribute(), c));
        conflicts.values().forEach(c -> System.out.println("  " + c.attribute() + " -> " + c.kind() + ": "
                + c.values().stream().map(v -> v.value() + " " + v.source()).toList()));
        assertThat(conflicts.get("trading status").kind()).isEqualTo(Kind.CHANGE_OVER_TIME);
        assertThat(conflicts.get("trading status").values()).extracting(Finding::value).containsExactly("ACTIVE", "DISSOLVED");
        assertThat(conflicts.get("registered address").kind()).isEqualTo(Kind.CONTESTED);
        assertThat(out.report().text()).contains("current: DISSOLVED", "Hartcliffe", "SR-RS-01", "Mill Lane", "CR-08812");

        banner("STAGE 3c - what 'just keep the latest value' would have reported instead");
        Map<String, Finding> latestWins = new LinkedHashMap<>();
        for (Finding f : out.shopChecks().get(0).findings()) {
            latestWins.merge(f.attribute(), f, (a, b) -> b.source().date().isBefore(a.source().date()) ? a : b);
        }
        latestWins.values().forEach(f -> System.out.println("  " + f));
        System.out.println("  -> one address, no hint that a second register disagrees, and SR-RS-01 has vanished");
        assertThat(latestWins.values()).noneMatch(f -> f.source().sourceId().equals("SR-RS-01"));
    }

    @Test
    void stage4_scratchpad_phaseSummaries_forkedTheories() {
        AgentTracer tracer = new AgentTracer(false);
        MockChatModel model = quietModel(tracer);
        Path dir = workDir("stage4");
        ArchiveScan scan = new ArchiveScan(subagent(model, new FaultInjector().failAlways(B4_PAGE3, Fault.TIMEOUT)), dir);
        Outcome out = scan.run();

        banner("STAGE 4a - the scratchpad file: notes appended as results arrive (" + scan.scratchpad().file() + ")");
        List<String> notes = scan.scratchpad().read();
        notes.stream().limit(6).forEach(n -> System.out.println("  " + n));
        System.out.println("  ... " + notes.size() + " lines");
        assertThat(scan.scratchpad().lines("FINDING")).hasSize(7 + 4); // 7 invoice findings + 4 register facts
        assertThat(scan.scratchpad().lines("GAP")).singleElement().asString().contains("CLM-5351..CLM-5400");

        banner("STAGE 4b - the phase-1 summary: built from the file, seeds phase 2, keeps every source");
        String summary = out.phase1().render();
        System.out.println(summary.indent(2));
        assertThat(out.phase1().keyFindings()).hasSize(7).allMatch(f -> f.contains("| invoices-db |"));
        assertThat(out.phase1().shopsToCheck()).containsExactly(InvoiceArchive.AQUADRY);
        assertThat(out.phase1().openQuestions()).anyMatch(q -> q.startsWith("FlowFix Plumbing: 1 finding"));
        String phase2Task = model.lastPrompt().getUserMessage().getText(); // the shop agent's whole knowledge
        assertThat(phase2Task).contains("PHASE 1 SUMMARY").doesNotContain("lossDate"); // no raw invoices

        long digging = tracer.totalInputTokens();
        int handedBack = Tokens.estimate(Results.JSON.writeValueAsString(out.scans()));
        int seed = Tokens.estimate(summary);
        System.out.printf("  tokens read by subagents (all their calls) %6d%n  5 results handed to the coordinator   %6d"
                + "%n  phase-1 summary seeding phase 2          %6d%n", digging, handedBack, seed);
        assertThat(seed).isLessThan(handedBack);
        assertThat(handedBack).isLessThan((int) digging / 5);

        banner("STAGE 4c - fork a session (P5) to test two competing theories without mixing them");
        SessionService sessions = ClaimSessions.inMemory();
        String base = "scan-theories";
        sessions.create(CreateSessionRequest.builder().id(base).build());
        sessions.appendMessage(base, new UserMessage("Evidence so far:\n" + summary));
        sessions.appendMessage(base, AssistantMessage.builder().content("Read. One theory at a time.").build());
        ClaimSessions forks = new ClaimSessions(sessions, new CaseFacts(sessions));
        String deliberate = forks.fork(base, base + "-deliberate");
        String glitch = forks.fork(base, base + "-billing-glitch");
        ChatClient tester = ChatClient.builder(model).defaultSystem("ROLE: theory-tester\nTest ONE theory against the "
                + "evidence in this conversation. Say SUPPORTED or NOT SUPPORTED, and the next check.")
                .defaultAdvisors(SessionAdvisors.builder(sessions).build()).build();
        String a = tester.prompt().user(P11Script.THEORY_A).advisors(SessionAdvisors.session(deliberate)).call().content();
        String b = tester.prompt().user(P11Script.THEORY_B).advisors(SessionAdvisors.session(glitch)).call().content();
        System.out.println("  [" + deliberate + "] " + a + "\n  [" + glitch + "] " + b);
        assertThat(a).isEqualTo(P11Script.VERDICT_A);
        assertThat(b).isEqualTo(P11Script.VERDICT_B);
        assertThat(texts(sessions, deliberate)).contains("Theory A").doesNotContain("Theory B");
        assertThat(texts(sessions, glitch)).contains("Theory B").doesNotContain("Theory A");
        assertThat(texts(sessions, base)).doesNotContain("Theory");
    }

    @Test
    void stage5_crashAndResumeFromTheManifest() {
        Path dir = workDir("stage5");
        banner("STAGE 5a - the JVM 'dies' right after B4 starts");
        ArchiveScan first = new ArchiveScan(subagent(quietModel(new AgentTracer(false)), new FaultInjector()), dir)
                .crashAt("B4");
        assertThatThrownBy(first::run).isInstanceOf(SimulatedCrash.class);
        RunManifest afterCrash = RunManifest.openOrCreate(dir); // read back from disk, like a new process would
        afterCrash.items().forEach(i -> System.out.println("  manifest: " + i));
        assertThat(afterCrash.items()).filteredOn(i -> i.state() == State.DONE).extracting(RunManifest.Item::id)
                .containsExactly("B1", "B2", "B3", "B5");
        assertThat(afterCrash.items()).filteredOn(i -> i.id().equals("B4")).singleElement()
                .extracting(RunManifest.Item::state).isEqualTo(State.RUNNING);

        banner("STAGE 5b - restart: brand-new objects on the same directory resume the remaining work only");
        AgentTracer resumedCalls = new AgentTracer(false);
        Outcome resumed = new ArchiveScan(subagent(quietModel(resumedCalls), new FaultInjector()), dir).run();
        AgentTracer cleanCalls = new AgentTracer(false);
        Outcome clean = new ArchiveScan(subagent(quietModel(cleanCalls), new FaultInjector()), workDir("stage5-clean")).run();
        System.out.println("  ran after restart: " + resumed.ranThisTime() + " -> " + resumedCalls.calls().size()
                + " model calls (an uninterrupted run makes " + cleanCalls.calls().size() + ")");
        RunManifest.openOrCreate(dir).items().forEach(i -> System.out.println("  manifest: " + i));
        assertThat(resumed.ranThisTime()).containsExactly("B4", "SHOP:" + InvoiceArchive.AQUADRY);
        assertThat(resumedCalls.calls()).hasSize(7); // B4's 5 + the shop agent's 2
        assertThat(cleanCalls.calls()).hasSize(27);
        assertThat(RunManifest.openOrCreate(dir).items()).filteredOn(i -> i.id().equals("B4")).singleElement()
                .extracting(RunManifest.Item::starts).isEqualTo(2);
        assertThat(resumed.report().text()).isEqualTo(clean.report().text()); // same answer, a quarter of the cost
    }

    // ------------------------------------------------------------------ helpers

    private static MockChatModel quietModel(AgentTracer tracer) {
        return new MockChatModel(P11Script.NAME, P11Script.rules(), tracer);
    }

    private static ResilientSubagent subagent(MockChatModel model, FaultInjector faults) {
        return new ResilientSubagent(model, new InvoiceArchive(faults), BACKOFF);
    }

    private static String texts(SessionService sessions, String sessionId) {
        StringBuilder all = new StringBuilder();
        sessions.getEvents(sessionId, EventFilter.active()).forEach(e -> all.append(e.getMessage().getText()).append('\n'));
        return all.toString();
    }

    /** target/p11/<name>, emptied first so every run starts clean. */
    private static Path workDir(String name) {
        Path dir = Path.of("target", "p11", name);
        try {
            if (Files.exists(dir)) {
                try (Stream<Path> paths = Files.walk(dir)) {
                    for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(p);
                    }
                }
            }
            return Files.createDirectories(dir);
        }
        catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
