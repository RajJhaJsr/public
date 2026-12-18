package com.example.nfr.core;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Fixed server and fixed tool name: model-controlled URLs and dynamic tool discovery are forbidden.
 */
@Component
@ConditionalOnProperty(name = "nfr.policy.transport", havingValue = "mcp")
public class PolicyMcpClient {
  private final McpSyncClient client;
  private boolean initialized;

  @org.springframework.beans.factory.annotation.Autowired
  public PolicyMcpClient(@Value("${nfr.policy.mcp-url}") String url, ServiceTokenSupplier tokens) {
    this(url, (java.util.function.Supplier<String>) tokens);
  }

  public PolicyMcpClient(String url, String token) {
    this(url, () -> token);
  }

  private PolicyMcpClient(String url, java.util.function.Supplier<String> tokens) {
    var transport =
        HttpClientStreamableHttpTransport.builder(url)
            .endpoint("/mcp")
            .connectTimeout(Duration.ofSeconds(2))
            .maxResponseSize(65536)
            .openConnectionOnStartup(false)
            .requestBuilder(HttpRequest.newBuilder().timeout(Duration.ofSeconds(5)))
            .httpRequestCustomizer(
                (builder, method, endpoint, body, context) -> {
                  builder.setHeader("Authorization", "Bearer " + tokens.get());
                  Object headers = context.get("traceHeaders");
                  if (headers instanceof Map<?, ?> map)
                    for (String key : List.of("traceparent", "tracestate"))
                      if (map.get(key) instanceof String value) builder.setHeader(key, value);
                })
            .build();
    client =
        McpClient.sync(transport)
            .requestTimeout(Duration.ofSeconds(5))
            .initializationTimeout(Duration.ofSeconds(5))
            .transportContextProvider(
                () ->
                    io.modelcontextprotocol.common.McpTransportContext.create(
                        Map.of("traceHeaders", TraceHeaders.capture())))
            .build();
  }

  public String lookup(String specialist) {
    if (!Set.of("commercial", "privacy", "operations").contains(specialist))
      throw new Types.Denied("SPECIALIST_SCOPE_DENIED");
    initialize();
    var result =
        client.callTool(
            new McpSchema.CallToolRequest("lookupPolicy", Map.of("specialist", specialist)));
    if (Boolean.TRUE.equals(result.isError())) throw new IllegalStateException("MCP_TOOL_FAILED");
    String text =
        result.content().stream()
            .filter(c -> c instanceof McpSchema.TextContent)
            .map(c -> ((McpSchema.TextContent) c).text())
            .findFirst()
            .orElseThrow(() -> new Types.Invalid("MCP_EMPTY_RESULT"));
    if (text.length() > 16000) throw new Types.Invalid("MCP_RESULT_LIMIT");
    // The MCP tool returns JSON; reject schema drift before exposing it as evidence.
    var parsed = Json.read(text, Map.class);
    if (!("policy:" + specialist + ":v1").equals(parsed.get("evidenceId")))
      throw new Types.Invalid("MCP_POLICY_VERSION_MISMATCH");
    return text;
  }

  private synchronized void initialize() {
    if (!initialized) {
      client.initialize();
      initialized = true;
    }
  }

  @PreDestroy
  public void close() {
    client.closeGracefully();
  }
}
