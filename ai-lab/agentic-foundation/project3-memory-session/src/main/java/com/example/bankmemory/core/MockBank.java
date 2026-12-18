package com.example.bankmemory.core;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static com.example.bankmemory.core.CaseState.*;

/**
 * Read-only source; revision 2 changes ORD-100 only.
 */
public final class MockBank {
    private final int revision;
    private final Clock clock;

    public MockBank(int revision, Clock clock) {
        if (revision < 1 || revision > 2) throw new IllegalArgumentException("revision must be 1 or 2");
        this.revision = revision;
        this.clock = clock;
    }

    public int version(String id) {
        return switch (id) {
            case "ORD-100" -> revision;
            case "ORD-200" -> 1;
            default -> throw new IllegalArgumentException("Unknown order " + id);
        };
    }

    public Map<String, String> verbose(String id) {
        int v = version(id);
        var data = new LinkedHashMap<String, String>();
        data.put("orderId", id);
        data.put("amount", id.equals("ORD-100") ? "1250.75" : "349.20");
        data.put("currency", "INR");
        data.put("transactionDate", "2026-11-10");
        data.put("status", id.equals("ORD-100") ? (v == 2 ? "REFUNDED" : "PENDING") : "SETTLED");
        data.put("expectation", id.equals("ORD-100") ? "Refund by 2026-11-30" : "Confirm settlement");
        data.put("sourceVersion", Integer.toString(v));
        data.put("observedAt", clock.instant().toString());
        for (int i = 0; i < 42; i++) data.put("irrelevant_" + i, "synthetic-verbose-metadata-" + i);
        return data;
    }

    public static Map<String, String> trim(Map<String, String> raw) {
        var result = new LinkedHashMap<String, String>();
        for (String k : List.of("orderId", "amount", "currency", "transactionDate", "status", "expectation", "sourceVersion", "observedAt"))
            result.put(k, Objects.requireNonNull(raw.get(k), "Missing " + k));
        return Collections.unmodifiableMap(result);
    }

    public Facts lookup(String id) {
        var m = trim(verbose(id));
        return new Facts(m.get("orderId"), new BigDecimal(m.get("amount")), m.get("currency"), LocalDate.parse(m.get("transactionDate")), m.get("status"), m.get("expectation"), Integer.parseInt(m.get("sourceVersion")), Instant.parse(m.get("observedAt")));
    }
}
