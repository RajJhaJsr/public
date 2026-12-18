package com.example.agents;

import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.StreamReadFeature;
import java.util.Map;

/** Strict APPLICATION contract codec. A2A protocol messages use the SDK's separate codec. */
public final class Json {
    private Json() {}
    public static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).build();
    public static String write(Object value) { return MAPPER.writeValueAsString(value); }
    public static <T> T read(String text, Class<T> type) { return MAPPER.readValue(text, type); }
    public static <T> T convert(Object value, Class<T> type) { return MAPPER.convertValue(value, type); }
    @SuppressWarnings("unchecked") public static Map<String,Object> map(Object value) {
        return MAPPER.convertValue(value, Map.class);
    }
}
