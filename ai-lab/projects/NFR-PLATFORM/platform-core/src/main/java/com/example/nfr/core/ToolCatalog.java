package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Component;

@Component
public class ToolCatalog {
  private final Map<String, ToolCallback> tools;

  public ToolCatalog(List<ToolCallbackProvider> providers) {
    var map = new HashMap<String, ToolCallback>();
    for (var p : providers)
      for (var t : p.getToolCallbacks())
        if (map.putIfAbsent(t.getToolDefinition().name(), t) != null)
          throw new IllegalStateException("DUPLICATE_TOOL_NAME");
    tools = Map.copyOf(map);
  }

  public List<ToolCallback> allowed(String domain) {
    if (Set.of("report", "judge", "answer").contains(domain)) return List.of();
    Set<String> names =
        domain.startsWith("contract")
            ? Set.of("contractPolicy")
            : Set.of("paymentDetails", "settlementEvents", "searchPolicy");
    return tools.values().stream()
        .filter(t -> names.contains(t.getToolDefinition().name()))
        .sorted(Comparator.comparing(t -> t.getToolDefinition().name()))
        .toList();
  }

  public ToolResult invoke(RunInput run, ToolCall call) {
    ToolCallback tool =
        allowed(run.domain()).stream()
            .filter(t -> t.getToolDefinition().name().equals(call.name()))
            .findFirst()
            .orElseThrow(() -> new Denied("TOOL_NOT_ALLOWED"));
    String result = tool.call(call.arguments(), new ToolContext(Map.of("run", run)));
    if (result.length() > 16000) throw new Invalid("TOOL_RESULT_LIMIT");
    var value = Json.read(result, Map.class);
    Object id = value.get("evidenceId");
    return new ToolResult(
        call.id(),
        call.name(),
        result,
        id instanceof String ? List.of(id.toString()) : List.of(),
        null);
  }
}
