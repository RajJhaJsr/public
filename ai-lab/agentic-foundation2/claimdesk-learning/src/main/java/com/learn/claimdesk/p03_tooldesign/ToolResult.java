package com.learn.claimdesk.p03_tooldesign;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * What every P3 tool returns, success or failure, serialised to JSON for the model.
 * <p>
 * "Operation failed" tells the model nothing. A structured error tells it what to do next:
 * <pre>
 *   category    retryable  what the agent should do
 *   TRANSIENT   yes        retry the same input once (timeout, service down)
 *   VALIDATION  no         fix the input and call again; repeating the same input fails again
 *   BUSINESS    no         explain the rule to the customer, using customerMessage
 *   PERMISSION  no         do not retry, do not work around it; escalate to a person
 * </pre>
 * Two audiences: {@code messageForModel} may hold internal detail (ids, rule names) so the model
 * can reason; {@code customerMessage} is safe to show as-is. MCP tool results carry the same idea
 * in their {@code isError} flag (stage 5).
 *
 * @param data     the useful fields on success: short, with ids, never the whole record
 * @param nextStep a hint for the model about what to do with this result
 */
@JsonInclude(JsonInclude.Include.NON_NULL) // leave nulls out: every token in a tool result costs
public record ToolResult(boolean isError, Category category, Boolean isRetryable, String messageForModel,
        String customerMessage, Object data, String nextStep) {

    public enum Category {
        TRANSIENT, VALIDATION, BUSINESS, PERMISSION
    }

    /** Success. An empty list is a success too: "we looked and found nothing" is an answer. */
    public static ToolResult ok(Object data, String nextStep) {
        return new ToolResult(false, null, null, null, null, data, nextStep);
    }

    public static ToolResult transientError(String messageForModel) {
        return new ToolResult(true, Category.TRANSIENT, true, messageForModel,
                "Our system is not responding right now. Please try again in a few minutes.",
                null, "Retry once with the same input. If it fails again, tell the customer to try later.");
    }

    public static ToolResult validation(String messageForModel) {
        return new ToolResult(true, Category.VALIDATION, false, messageForModel, null, null,
                "Fix the input as described and call again. Do not repeat the same input.");
    }

    public static ToolResult business(String messageForModel, String customerMessage) {
        return new ToolResult(true, Category.BUSINESS, false, messageForModel, customerMessage, null,
                "Do not retry. Explain to the customer using customerMessage.");
    }

    public static ToolResult permission(String messageForModel) {
        return new ToolResult(true, Category.PERMISSION, false, messageForModel,
                "I can't access that from here, so I've asked a colleague to look into it.",
                null, "Do not retry or try another tool to get around this. Escalate to a person.");
    }
}
