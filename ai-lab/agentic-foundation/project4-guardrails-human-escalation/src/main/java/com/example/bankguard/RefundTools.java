package com.example.bankguard;

import com.example.bankguard.core.*;

import java.util.*;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Request-scoped adapter; actor is injected by the host, never a model argument.
 */
public final class RefundTools {
    final RefundPolicy policy;
    final RefundPolicy.Actor actor;
    RefundCase state;
    final List<String> audit = new ArrayList<>();
    int requestInvocations;

    public RefundTools(RefundPolicy policy, RefundPolicy.Actor actor, RefundCase state) {
        this.policy = policy;
        this.actor = actor;
        this.state = state;
    }

    Map<String, Object> apply(RefundPolicy.Result result) {
        state = result.state();
        audit.add(result.code());
        return Map.of("code", result.code(), "message", result.message(), "status", state.status().name());
    }

    @Tool(name = "get_customer", description = "Verify the supplied customer ID against the trusted case principal and payment ownership. Must precede refund requests.")
    public Map<String, Object> verify(@ToolParam(description = "Customer identifier, e.g. CUS-100") String customerId) {
        return apply(policy.verify(state, actor, customerId));
    }

    @Tool(name = "process_refund", description = "Request a refund for the exact case payment and USD cents. Does NOT move money; returns pending approval or policy escalation. Never use before customer verification.")
    public Map<String, Object> request(String paymentId, long cents) {
        requestInvocations++;
        return apply(policy.request(state, actor, paymentId, cents));
    }

    @Tool(name = "legacy_payment_status", description = "Read simulated legacy status after verification; normalize the returned status before model use.")
    public Map<String, Object> legacy(String format) {
        if (!state.verified() || actor.role() != RefundPolicy.Role.SUPPORT_AGENT) return Map.of("code", "FORBIDDEN");
        return format.equals("unix") ? Map.of("paymentId", state.paymentId(), "timestamp", 1796083200L, "status", 2, "internalDebug", "not for model") :
                Map.of("paymentId", state.paymentId(), "timestamp", "2026-12-01T00:00:00Z", "status", "SETTLED", "internalDebug", "not for model");
    }

    /**
     * Expose this separate class only on the controlled host execution path.
     */
    public static final class ExecutionTool {
        private final RefundTools tools;

        public ExecutionTool(RefundTools tools) {
            this.tools = tools;
        }

        @Tool(name = "execute_refund", description = "Commit an already approved exact simulated refund; requires human confirmation and independent domain approval.", requiresConfirmation = true)
        public Map<String, Object> execute(String paymentId, long cents) {
            return tools.apply(tools.policy.execute(tools.state, tools.actor, paymentId, cents));
        }
    }
}
