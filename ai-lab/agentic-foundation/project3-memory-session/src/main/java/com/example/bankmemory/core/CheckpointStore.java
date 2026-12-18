package com.example.bankmemory.core;

import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.time.*;
import java.util.*;

import static com.example.bankmemory.core.CaseState.*;

/**
 * Single-writer lab repository. Atomic replacement prevents readers seeing half a snapshot.
 * No cross-process CAS or database transaction with conversation memory.
 */
public final class CheckpointStore {
    private final Path directory;

    public CheckpointStore(Path directory) {
        this.directory = directory;
    }

    private Path path(String id) {
        validateId(id);
        return directory.resolve(id + ".properties");
    }

    public boolean exists(String id) {
        return Files.isRegularFile(path(id));
    }

    public void create(CaseState state) throws IOException {
        if (exists(state.id())) throw new IllegalStateException("Session already exists: " + state.id());
        save(state);
    }

    public void save(CaseState state) throws IOException {
        Files.createDirectories(directory);
        var p = new Properties();
        p.setProperty("schema", "1");
        p.setProperty("id", state.id());
        p.setProperty("context", state.conversationId());
        p.setProperty("parent", state.parentId());
        p.setProperty("orders", String.join(",", state.issues().keySet()));
        for (var issue : state.issues().values()) {
            String k = issue.orderId() + ".";
            p.setProperty(k + "next", issue.next().name());
            p.setProperty(k + "report", issue.report());
            if (issue.facts() != null) {
                var f = issue.facts();
                p.setProperty(k + "amount", f.amount().toPlainString());
                p.setProperty(k + "currency", f.currency());
                p.setProperty(k + "date", f.transactionDate().toString());
                p.setProperty(k + "status", f.status());
                p.setProperty(k + "expectation", f.expectation());
                p.setProperty(k + "version", Integer.toString(f.sourceVersion()));
                p.setProperty(k + "observed", f.observedAt().toString());
            }
        }
        Path tmp = Files.createTempFile(directory, "snapshot-", ".tmp");
        try {
            try (var out = new FileOutputStream(tmp.toFile())) {
                p.store(out, "Project 3 demo checkpoint");
                out.getFD().sync();
            }
            // Fail rather than silently weakening the atomic replacement guarantee.
            Files.move(tmp, path(state.id()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    public CaseState load(String id) throws IOException {
        var p = new Properties();
        try (var in = Files.newInputStream(path(id))) {
            p.load(in);
        }
        if (!"1".equals(p.getProperty("schema")) || !id.equals(p.getProperty("id")))
            throw new IOException("Unsupported or wrong snapshot");
        try {
            Map<String, Issue> issues = new TreeMap<>();
            for (String order : req(p, "orders").split(",")) {
                validateId(order);
                String k = order + ".";
                Step step = Step.valueOf(req(p, k + "next"));
                Facts f = step == Step.LOOKUP ? null : new Facts(order, new BigDecimal(req(p, k + "amount")), req(p, k + "currency"),
                        LocalDate.parse(req(p, k + "date")), req(p, k + "status"), req(p, k + "expectation"),
                        Integer.parseInt(req(p, k + "version")), Instant.parse(req(p, k + "observed")));
                issues.put(order, new Issue(order, step, f, req(p, k + "report")));
            }
            return new CaseState(id, req(p, "context"), req(p, "parent"), issues);
        } catch (RuntimeException ex) {
            throw new IOException("Corrupt snapshot: " + id, ex);
        }
    }

    private static String req(Properties p, String key) {
        return Objects.requireNonNull(p.getProperty(key), key);
    }
}
