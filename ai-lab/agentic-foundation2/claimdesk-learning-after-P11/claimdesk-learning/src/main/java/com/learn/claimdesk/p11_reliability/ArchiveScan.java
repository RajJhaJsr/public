package com.learn.claimdesk.p11_reliability;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

import com.learn.claimdesk.p11_reliability.ReportBuilder.Report;
import com.learn.claimdesk.p11_reliability.Results.PhaseSummary;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * The coordinator of the 500-claim scan. Its plan is fixed (five batches, then the suspicious shops), so it is code,
 * a workflow (P8), not a model; the subagents are the model parts. The same rules hold for a model coordinator (P10).
 * <pre>
 *   phase 1: 5 scanner subagents in parallel  -> state files + scratchpad   (verbose digging stays in subagents)
 *            phase-1 summary, built from the scratchpad FILE                (the only hand-over to phase 2)
 *   phase 2: shop-register subagent per suspicious shop, seeded by that summary
 *   report : established vs contested, coverage
 * </pre>
 * Everything goes through the {@link RunManifest}, so a new ArchiveScan on the same directory resumes a crashed run.
 */
public class ArchiveScan {

    /** Stands for the JVM dying. An Error, so no "keep going" catch can swallow it, just like a real crash. */
    public static class SimulatedCrash extends Error {
        public SimulatedCrash(String itemId) {
            super("Simulated crash while running " + itemId);
        }
    }

    public record Outcome(List<SubagentResult> scans, PhaseSummary phase1, List<SubagentResult> shopChecks,
            Report report, List<String> ranThisTime) {
    }

    private final ResilientSubagent subagent;
    private final Path dir;
    private final RunManifest manifest;
    private final Scratchpad scratchpad;
    private final List<String> ranThisTime = Collections.synchronizedList(new ArrayList<>());
    private String crashAt;

    public ArchiveScan(ResilientSubagent subagent, Path workDir) {
        this.subagent = subagent;
        this.dir = workDir;
        this.manifest = RunManifest.openOrCreate(workDir); // finds the old manifest after a restart
        this.scratchpad = new Scratchpad(workDir.resolve("scratchpad.md"));
    }

    /** For stage 5: "crash" right after this item has been started. */
    public ArchiveScan crashAt(String itemId) {
        this.crashAt = itemId;
        return this;
    }

    public Outcome run() {
        List<String> batches = InvoiceArchive.batchIds();
        runPhase("phase 1 (scan)", batches, subagent::scanBatch);
        List<SubagentResult> scans = batches.stream().map(manifest::result).toList(); // from the state files

        PhaseSummary phase1 = summarisePhase1();
        write("phase-1-summary.md", phase1.render());

        List<String> shopItems = phase1.shopsToCheck().stream().map(s -> "SHOP:" + s).toList();
        runPhase("phase 2 (shops)", shopItems, id -> subagent.checkShop(id.substring(5), phase1.render()));
        List<SubagentResult> shopChecks = shopItems.stream().map(manifest::result).toList();

        Report report = ReportBuilder.build(scans, shopChecks);
        write("report.md", report.text());
        return new Outcome(scans, phase1, shopChecks, report, List.copyOf(ranThisTime));
    }

    public Scratchpad scratchpad() {
        return scratchpad;
    }

    /** Runs the items not DONE yet, in parallel. One item's failure is a result, never a reason to stop the others. */
    private void runPhase(String phase, List<String> ids, Function<String, SubagentResult> work) {
        manifest.plan(ids);
        List<String> todo = ids.stream().filter(id -> !manifest.isDone(id)).toList();
        System.out.println("  [coordinator] " + phase + ": " + (ids.size() - todo.size()) + " item(s) already done, "
                + "running " + todo);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            todo.forEach(id -> futures.add(pool.submit(() -> runItem(id, work))));
            for (Future<?> future : futures) {
                future.get();
            }
        }
        catch (ExecutionException e) {
            if (e.getCause() instanceof Error error) {
                throw error; // the crash: everything stops here, like a killed JVM
            }
            throw new IllegalStateException(e.getCause());
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void runItem(String id, Function<String, SubagentResult> work) {
        manifest.start(id);
        if (id.equals(crashAt)) {
            throw new SimulatedCrash(id);
        }
        SubagentResult result = work.apply(id); // never throws: failures come back as data
        scratchpad.record(result);
        manifest.done(id, result); // after the notes: a crash in between re-runs the item, and the notes de-duplicate
        ranThisTime.add(id);
    }

    /** Re-reads the scratchpad file; not this object's memory, which a crash would have lost. */
    private PhaseSummary summarisePhase1() {
        // Phase-1 findings are the invoice ones (after a crash in phase 2, the file also holds register facts).
        List<String> findings = scratchpad.lines("FINDING").stream().filter(f -> f.contains("| invoices-db |")).toList();
        Map<String, Integer> perShop = new LinkedHashMap<>();
        findings.forEach(f -> perShop.merge(f.substring(0, f.indexOf(" | ")), 1, Integer::sum));
        List<String> open = new ArrayList<>(scratchpad.lines("GAP"));
        List<String> shops = new ArrayList<>();
        perShop.forEach((shop, n) -> {
            if (n >= 2) {
                shops.add(shop); // a pattern: worth a phase-2 check
            }
            else {
                open.add(shop + ": " + n + " finding, no pattern yet; noted, not investigated further");
            }
        });
        List<String> keyFindings = findings.stream().map(f -> f.substring(f.indexOf(" | ") + 3)).toList();
        return new PhaseSummary(1, "scan invoices in " + InvoiceArchive.CLAIMS + " archived claims",
                scratchpad.lines("COVERED"), keyFindings, open, shops);
    }

    private void write(String fileName, String text) {
        try {
            Files.writeString(dir.resolve(fileName), text);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
