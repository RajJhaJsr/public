package dev.copilot;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

public final class Json {
  private Json() {}

  public static final ObjectMapper MAPPER =
      JsonMapper.builder()
          .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
          .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .build();

  public static String write(Object v) {
    try {
      return MAPPER.writeValueAsString(v);
    } catch (Exception e) {
      throw new Types.Failure("JSON_WRITE", e);
    }
  }

  public static <T> T read(String s, Class<T> t) {
    try {
      return MAPPER.readValue(s, t);
    } catch (Exception e) {
      throw new Types.Failure("INVALID_JSON", e);
    }
  }

  public static JsonNode tree(String s) {
    return read(s, JsonNode.class);
  }

  public static String hash(Object o) {
    return sha(write(o));
  }

  public static String sha(String s) {
    return sha(s.getBytes(StandardCharsets.UTF_8));
  }

  public static String sha(byte[] b) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
