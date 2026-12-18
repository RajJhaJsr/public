package com.example.p2.client;

import com.example.p2.common.ToolResult;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

import java.util.Map;

import static com.example.p2.common.ToolResult.Category.*;

/**
 * Read raw protocol result before a generic adapter can flatten it.
 */
public final class McpGateway {
    public static final String TOOL = "get_payment_status";
    private final McpSyncClient client;

    public McpGateway(McpSyncClient client) {
        this.client = client;
    }

    public CallToolResult raw(String paymentId, String requestId) {
        return client.callTool(CallToolRequest.builder(TOOL).arguments(Map.of("paymentId", paymentId, "requestId", requestId)).build());
    }

    public ToolResult lookup(String paymentId, String requestId) {
        CallToolResult wire;
        try {
            wire = raw(paymentId, requestId);
        } catch (RuntimeException ex) {
            // Conservative: unknown transport/protocol/auth failures must not be blindly retried.
            // Production: classify known transport exceptions and statuses explicitly.
            return ToolResult.failure(ACCESS, false, "MCP_CALL_FAILED", "Could not access the payment service.");
        }
        return decode(wire);
    }

    public static ToolResult decode(CallToolResult wire) {
        try {
            return ToolResult.decode(Boolean.TRUE.equals(wire.isError()), wire.structuredContent());
        } catch (RuntimeException ex) {
            return ToolResult.failure(PROTOCOL, false, "INVALID_MCP_RESULT", "Payment service returned an invalid result.");
        }
    }
}
