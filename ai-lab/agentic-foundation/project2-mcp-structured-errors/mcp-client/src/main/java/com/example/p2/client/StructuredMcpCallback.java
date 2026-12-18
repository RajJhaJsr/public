package com.example.p2.client;

import com.example.p2.common.*;

import java.util.*;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.json.JsonMapper;

/**
 * Preserve the discovered schema/name but execute against raw MCP to preserve error metadata.
 */
public final class StructuredMcpCallback implements ToolCallback {
    private final ToolDefinition definition;
    private final McpGateway gateway;
    private final RetryPolicy retry;
    private final RetryPolicy.Sleeper sleeper;
    private final JsonMapper json = JsonMapper.builder().build();

    public StructuredMcpCallback(ToolDefinition definition, McpGateway gateway, RetryPolicy retry, RetryPolicy.Sleeper sleeper) {
        this.definition = definition;
        this.gateway = gateway;
        this.retry = retry;
        this.sleeper = sleeper;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return definition;
    }

    @Override
    public String call(String input) {
        String paymentId, requestId;
        try {
            var node = json.readTree(input);
            if (!node.isObject() || !node.path("paymentId").isString() || !node.path("requestId").isString())
                throw new IllegalArgumentException();
            paymentId = node.path("paymentId").asString();
            requestId = node.path("requestId").asString();
        } catch (RuntimeException ex) {
            return json.writeValueAsString(ToolResult.failure(ToolResult.Category.VALIDATION, false, "INVALID_ARGUMENTS", "Provide paymentId and requestId strings.").envelope());
        }
        var outcome = retry.execute(() -> gateway.lookup(paymentId, requestId), sleeper);
        var envelope = new LinkedHashMap<String, Object>(outcome.result().envelope());
        envelope.put("attempts", outcome.attempts().size());
        envelope.put("retryExhausted", outcome.exhausted());
        return json.writeValueAsString(envelope);
    }
}
