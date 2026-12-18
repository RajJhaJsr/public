package com.example.agents;

import org.springframework.core.io.ClassPathResource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static com.example.agents.Contracts.*;

/** Tiny read-only data adapters. Replace these with authorized service clients in a real app. */
public final class Fixtures {
    private Fixtures() {}
    public record Shipment(String trackingId, String state, String reason, String eta, int sourceVersion,
            long demoDelayMs, boolean demoFailure) {}
    public record RefundPolicy(String version, int minimumDaysLate, long maximumPaidMinor, String currency) {}
    public static OrderSnapshot order(String id) {
        return Arrays.stream(load("data/orders.json", OrderSnapshot[].class))
                .filter(o -> o.orderId().equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown lab order"));
    }
    public static Shipment shipment(String id) {
        return Arrays.stream(load("data/shipments.json", Shipment[].class))
                .filter(s -> s.trackingId().equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown tracking reference"));
    }
    public static RefundPolicy refundPolicy() { return load("data/refund-policy.json", RefundPolicy.class); }
    private static <T> T load(String path, Class<T> type) {
        try (var in = new ClassPathResource(path).getInputStream()) {
            return Json.read(new String(in.readAllBytes(), StandardCharsets.UTF_8), type);
        } catch (IOException e) { throw new IllegalStateException("Missing fixture " + path, e); }
    }
}
