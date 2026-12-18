package com.example.nfr.core;

import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.*;
import io.opentelemetry.context.propagation.TextMapGetter;
import java.util.*;

public final class TraceHeaders {
  private TraceHeaders() {}

  public static Map<String, String> capture() {
    var result = new HashMap<String, String>();
    W3CTraceContextPropagator.getInstance().inject(Context.current(), result, Map::put);
    return result;
  }

  public static Scope restore(String json) {
    @SuppressWarnings("unchecked")
    Map<String, String> headers = json == null ? Map.of() : Json.read(json, Map.class);
    return W3CTraceContextPropagator.getInstance()
        .extract(
            Context.current(),
            headers,
            new TextMapGetter<Map<String, String>>() {
              public Iterable<String> keys(Map<String, String> h) {
                return h.keySet();
              }

              public String get(Map<String, String> h, String key) {
                return h == null ? null : h.get(key);
              }
            })
        .makeCurrent();
  }
}
