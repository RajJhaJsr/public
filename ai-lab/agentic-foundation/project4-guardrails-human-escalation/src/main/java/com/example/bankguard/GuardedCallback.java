package com.example.bankguard;

import com.example.bankguard.core.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.ai.chat.model.ToolContext;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

/**
 * Decorator = pre/post hook equivalent. Never discard original schema or confirmation metadata.
 */
public final class GuardedCallback implements ToolCallback {
    private final ToolCallback delegate;
    private final RefundTools tools;
    private final JsonMapper json = JsonMapper.builder().build();

    public GuardedCallback(ToolCallback delegate, RefundTools tools) {
        this.delegate = delegate;
        this.tools = tools;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String input) {
        return intercept(input, null);
    }

    @Override
    public String call(String input, ToolContext context) {
        return intercept(input, context);
    }

    private String intercept(String input, ToolContext context) {
        String name = getToolDefinition().name();
        if (name.equals("process_refund")) {
            String payment;
            long cents;
            try {
                var n = json.readTree(input);
                if (!n.isObject() || !n.path("paymentId").isString() || !n.path("cents").isIntegralNumber() || !n.path("cents").canConvertToLong())
                    throw new IllegalArgumentException();
                payment = n.path("paymentId").asString();
                cents = n.path("cents").asLong();
            } catch (RuntimeException ex) {
                tools.audit.add("INVALID_ARGUMENTS");
                return json.writeValueAsString(Map.of("code", "INVALID_ARGUMENTS", "message", "Provide paymentId and integer USD cents"));
            }
            var gate = tools.policy.preflight(tools.state, tools.actor, payment, cents);
            // Redirect policy exceptions without executing the annotated request tool.
            if (Set.of("LIMIT_EXCEEDED", "POLICY_EXCEPTION").contains(gate.code())) {
                if (tools.state.status() != RefundCase.Status.OPEN)
                    return json.writeValueAsString(Map.of("code", "INVALID_STATE"));
                return json.writeValueAsString(tools.apply(tools.policy.escalate(tools.state, gate.code())));
            }
            if (!gate.code().equals("ALLOWED")) {
                tools.audit.add("BLOCKED:" + gate.code());
                return json.writeValueAsString(Map.of("code", gate.code(), "message", gate.message()));
            }
        }
        String output = context == null ? delegate.call(input) : delegate.call(input, context);
        if (name.equals("legacy_payment_status")) {
            try {
                var n = json.readTree(output);
                if (n.has("code")) return output;
                var ts = n.path("timestamp");
                return json.writeValueAsString(Escalation.normalize(Map.of("paymentId", n.path("paymentId").asString(), "timestamp", ts.isNumber() ? ts.asLong() : ts.asString(), "status", n.path("status").asString())));
            } catch (RuntimeException ex) {
                tools.audit.add("NORMALIZATION_FAILED");
                return json.writeValueAsString(Map.of("code", "NORMALIZATION_FAILED"));
            }
        }
        return output;
    }
}
