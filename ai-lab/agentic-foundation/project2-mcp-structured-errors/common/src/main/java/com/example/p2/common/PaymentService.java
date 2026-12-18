package com.example.p2.common;

import java.util.*;

import static com.example.p2.common.ToolResult.Category.*;

/**
 * Fake business data; all network transport and tool execution are real.
 */
public final class PaymentService {
    private final Set<String> seen = new LinkedHashSet<>();

    public synchronized ToolResult lookup(String paymentId, String requestId) {
        if (paymentId == null || !paymentId.matches("PAY-[A-Z0-9]{1,20}") || requestId == null || !requestId.matches("[A-Za-z0-9-]{1,64}"))
            return ToolResult.failure(VALIDATION, false, "INVALID_INPUT", "Provide a valid payment ID and request ID.");
        return switch (paymentId) {
            case "PAY-100" -> found(paymentId);
            case "PAY-FLAKY" -> {
                if (seen.contains(requestId)) yield found(paymentId);
                if (seen.size() >= 1000) seen.remove(seen.iterator().next()); // bounded teaching fixture
                seen.add(requestId);
                yield ToolResult.failure(TRANSIENT, true, "UPSTREAM_TIMEOUT", "Payment service temporarily unavailable; try again.");
            }
            case "PAY-DOWN" ->
                    ToolResult.failure(TRANSIENT, true, "UPSTREAM_UNAVAILABLE", "Payment service temporarily unavailable.");
            case "PAY-BLOCKED" ->
                    ToolResult.failure(BUSINESS, false, "POLICY_RESTRICTED", "Payment status is restricted by policy; contact support.");
            case "PAY-PRIVATE" ->
                    ToolResult.failure(PERMISSION, false, "ACCESS_DENIED", "You are not authorized to view this payment.");
            default -> ToolResult.success(List.of());
        };
    }

    private ToolResult found(String id) {
        return ToolResult.success(List.of(Map.of("paymentId", id, "status", "SETTLED", "amount", "7300.00", "currency", "INR")));
    }
}
