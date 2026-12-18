package com.learn.claimdesk.p11_reliability;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

import com.learn.claimdesk.p11_reliability.Results.Finding;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * A plain text file of key notes, appended as results arrive and RE-READ at phase boundaries. A long job's notes
 * must not live only in someone's context (a model's, or one JVM's memory): context gets summarised, compacted or
 * lost in a crash; a file does not. Each line starts with a kind and keeps its source:
 * <pre>
 *   COVERED B1 CLM-5001..CLM-5100: 100/100 claims (COMPLETE)
 *   FINDING AquaDry Restorations | CLM-5042 DUPLICATE_REF: INV-AD-7042 also billed on ... [INV-AD-7042 | invoices-db | ...]
 *   GAP B4 CLM-5301..CLM-5400: not covered CLM-5351..CLM-5400 (SOURCE_UNAVAILABLE)
 * </pre>
 */
public class Scratchpad {

    private final Path file;

    public Scratchpad(Path file) {
        this.file = file;
    }

    /** Notes everything the coordinator will need later from one result: coverage, findings, gaps. */
    public void record(SubagentResult result) {
        note("COVERED " + result.scope() + ": " + result.itemsChecked() + "/" + result.itemsInScope() + " ("
                + result.status() + ")");
        for (Finding finding : result.findings()) {
            note("FINDING " + finding.shop() + " | " + finding);
        }
        if (result.error() != null) {
            note("GAP " + result.scope() + ": not covered " + result.error().notCovered() + " ("
                    + result.error().failureType() + " at " + result.error().source() + ")");
        }
    }

    /** Appends one line. synchronized: parallel subagents finish at the same time. */
    public synchronized void note(String line) {
        try {
            Files.writeString(file, line + System.lineSeparator(), StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reads the file back. Duplicates are dropped: after a crash an item may run twice and note the same lines again,
     * and the notes must stay correct anyway (re-running is safe because scanning only reads).
     */
    public synchronized List<String> read() {
        if (!Files.exists(file)) {
            return List.of();
        }
        try {
            return new ArrayList<>(new LinkedHashSet<>(Files.readAllLines(file)));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The lines of one kind, without the kind word, sorted: parallel runs append in any order. */
    public List<String> lines(String kind) {
        return read().stream().filter(l -> l.startsWith(kind + " ")).map(l -> l.substring(kind.length() + 1))
                .sorted().toList();
    }

    public Path file() {
        return file;
    }
}
