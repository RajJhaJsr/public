package com.example.agents;

import org.a2aproject.sdk.jsonrpc.common.json.JsonUtil;
import org.a2aproject.sdk.jsonrpc.common.json.JsonProcessingException;

/** Keep the SDK codec (including its A2A-specific Part and response wrappers).
 * Translate checked codec errors once at the transport boundary.
 */
final class A2aJson {
    private A2aJson() {}
    static String toJson(Object value) {
        try {
            String encoded = JsonUtil.toJson(value);
            // JSON-RPC parse/invalid-request errors must explicitly echo id:null.
            if (value instanceof org.a2aproject.sdk.jsonrpc.common.wrappers.A2AErrorResponse response
                    && response.getId() == null) {
                var object = com.google.gson.JsonParser.parseString(encoded).getAsJsonObject();
                object.add("id", com.google.gson.JsonNull.INSTANCE);
                return object.toString();
            }
            return encoded;
        }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Cannot encode A2A payload", e); }
    }
    static <T> T fromJson(String text, Class<T> type) {
        try { return JsonUtil.fromJson(text, type); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Cannot decode A2A payload", e); }
    }
}
