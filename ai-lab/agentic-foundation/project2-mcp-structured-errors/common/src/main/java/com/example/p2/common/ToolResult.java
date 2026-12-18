package com.example.p2.common;

import java.util.*;

/**
 * Application contract independent of MCP and Spring. No error is represented as empty success.
 */
public record ToolResult(boolean isError, List<Map<String, String>> data, ErrorInfo error) {
    public enum Category {TRANSIENT, VALIDATION, BUSINESS, PERMISSION, ACCESS, PROTOCOL}

    public record ErrorInfo(Category errorCategory, boolean isRetryable, String code, String message) {
        public ErrorInfo {
            Objects.requireNonNull(errorCategory);
            Objects.requireNonNull(code);
            Objects.requireNonNull(message);
            if (isRetryable && errorCategory != Category.TRANSIENT)
                throw new IllegalArgumentException("Only known transient errors may be retried");
        }
    }

    public ToolResult {
        data = List.copyOf(data);
        if (isError != (error != null) || (isError && !data.isEmpty()))
            throw new IllegalArgumentException("Invalid result envelope");
    }

    public static ToolResult success(List<Map<String, String>> data) {
        return new ToolResult(false, data, null);
    }

    public static ToolResult failure(Category c, boolean retryable, String code, String message) {
        return new ToolResult(true, List.of(), new ErrorInfo(c, retryable, code, message));
    }

    public boolean empty() {
        return !isError && data.isEmpty();
    }

    public Map<String, Object> payload() {
        return isError ? Map.of("data", data, "error", Map.of("errorCategory", error.errorCategory().name(), "isRetryable", error.isRetryable(), "code", error.code(), "message", error.message())) : Map.of("data", data);
    }

    public Map<String, Object> envelope() {
        var m = new LinkedHashMap<String, Object>(payload());
        m.put("isError", isError);
        return m;
    }

    /**
     * Strictly validate the fields we consume. Never treat malformed data as success.
     */
    public static ToolResult decode(boolean flag, Object payload) {
        if (!(payload instanceof Map<?, ?> m) || !(m.get("data") instanceof List<?> list))
            throw new IllegalArgumentException("Missing data array");
        if (flag) {
            if (!list.isEmpty() || !(m.get("error") instanceof Map<?, ?> e) || !(e.get("isRetryable") instanceof Boolean retry))
                throw new IllegalArgumentException("Invalid error envelope");
            return failure(Category.valueOf(text(e, "errorCategory")), retry, text(e, "code"), text(e, "message"));
        }
        if (m.get("error") != null) throw new IllegalArgumentException("Success contains error");
        var data = new ArrayList<Map<String, String>>();
        for (Object row : list) {
            if (!(row instanceof Map<?, ?> r)) throw new IllegalArgumentException("Invalid payment row");
            data.add(Map.of("paymentId", text(r, "paymentId"), "status", text(r, "status"), "amount", text(r, "amount"), "currency", text(r, "currency")));
        }
        return success(data);
    }

    private static String text(Map<?, ?> m, String key) {
        if (!(m.get(key) instanceof String s) || s.isBlank())
            throw new IllegalArgumentException("Invalid field: " + key);
        return s;
    }
}
