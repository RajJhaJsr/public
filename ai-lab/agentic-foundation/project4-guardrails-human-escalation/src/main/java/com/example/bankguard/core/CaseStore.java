package com.example.bankguard.core;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Instant;
import java.util.Properties;
import java.util.function.Function;

import static java.nio.file.StandardOpenOption.*;

/**
 * Local lab repository. Cooperative single writer across JVMs, atomic rename. Directory is host-trusted.
 */
public final class CaseStore {
    private final Path dir;

    public CaseStore(Path dir) {
        this.dir = dir;
    }

    private Path path(String id) {
        if (!id.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid case ID");
        return dir.resolve(id + ".properties");
    }

    private <T> T locked(String id, IO<T> work) throws IOException {
        Path file = path(id);
        Files.createDirectories(dir);
        try (var channel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"), CREATE, WRITE); var lock = channel.lock()) {
            return work.run();
        }
    }

    @FunctionalInterface
    private interface IO<T> {
        T run() throws IOException;
    }

    public synchronized RefundCase create(RefundCase s) throws IOException {
        return locked(s.id(), () -> {
            if (Files.exists(path(s.id()))) throw new IllegalStateException("Case exists");
            save(s);
            return s;
        });
    }

    public synchronized RefundCase read(String id) throws IOException {
        return locked(id, () -> load(id));
    }

    public synchronized RefundPolicy.Result update(String id, Function<RefundCase, RefundPolicy.Result> command) throws IOException {
        return locked(id, () -> {
            var before = load(id);
            var result = command.apply(before);
            var after = result.state();
            if (!after.id().equals(id) || !after.principal().equals(before.principal()) || !after.paymentId().equals(before.paymentId()) || after.requestedCents() != before.requestedCents())
                throw new IllegalStateException("Case identity changed");
            if (result.changedFrom(before)) {
                if (after.revision() != before.revision() + 1) throw new IllegalStateException("Invalid revision");
                save(after);
            } else if (!after.equals(before)) throw new IllegalStateException("Unversioned change");
            return result;
        });
    }

    private RefundCase load(String id) throws IOException {
        Properties p = new Properties();
        try (var in = Files.newInputStream(path(id))) {
            p.load(in);
        }
        if (!id.equals(p.getProperty("id")) || !"1".equals(p.getProperty("schema")))
            throw new IOException("Invalid checkpoint");
        return new RefundCase(id, p.getProperty("principal"), p.getProperty("payment"), Long.parseLong(p.getProperty("cents")),
                Boolean.parseBoolean(p.getProperty("verified")), RefundCase.Status.valueOf(p.getProperty("status")), p.getProperty("approval"), p.getProperty("approver"),
                Instant.parse(p.getProperty("expires")), p.getProperty("reason"), p.getProperty("receipt"), Long.parseLong(p.getProperty("revision")));
    }

    private void save(RefundCase s) throws IOException {
        Properties p = new Properties();
        p.setProperty("schema", "1");
        p.setProperty("id", s.id());
        p.setProperty("principal", s.principal());
        p.setProperty("payment", s.paymentId());
        p.setProperty("cents", Long.toString(s.requestedCents()));
        p.setProperty("verified", Boolean.toString(s.verified()));
        p.setProperty("status", s.status().name());
        p.setProperty("approval", s.approvalId());
        p.setProperty("approver", s.approver());
        p.setProperty("expires", s.expiresAt().toString());
        p.setProperty("reason", s.reason());
        p.setProperty("receipt", s.receipt());
        p.setProperty("revision", Long.toString(s.revision()));
        Path tmp = Files.createTempFile(dir, "case-", ".tmp");
        try {
            try (var out = Files.newOutputStream(tmp)) {
                p.store(out, "Trusted lab checkpoint");
            }
            try (var ch = FileChannel.open(tmp, WRITE)) {
                ch.force(true);
            }
            Files.move(tmp, path(s.id()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
