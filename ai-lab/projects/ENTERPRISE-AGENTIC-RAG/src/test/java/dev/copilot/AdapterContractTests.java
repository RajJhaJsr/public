package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;

/** Real Spring AI SDK over HTTP, with an explicitly stubbed inference endpoint. */
class AdapterContractTests {
  @Test
  void strictTokenizerRejectsMissingZeroAndFractionalCounts() {
    for (String json : List.of("{}", "{\"tokens\":0}", "{\"tokens\":-1}", "{\"tokens\":1.5}"))
      assertThrows(Failure.class, () -> LiveModels.tokenCount(Json.tree(json)));
    assertEquals(7, LiveModels.tokenCount(Json.tree("{\"tokens\":7}")));
  }

  @Test
  void sdkChatEmbeddingUsageAndNoHiddenRetry() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    AtomicInteger calls = new AtomicInteger();
    AtomicBoolean fail = new AtomicBoolean();
    AtomicReference<String> requestBody = new AtomicReference<>();
    server.createContext(
        "/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          String body =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          String response;
          int status = 200;
          if (path.equals("/tokens")) response = "{\"tokens\":10}";
          else if (path.equals("/v1/embeddings")) {
            var values = new float[1024];
            values[0] = 1;
            response =
                Json.write(
                    Map.of(
                        "object",
                        "list",
                        "model",
                        "embedding",
                        "data",
                        List.of(Map.of("object", "embedding", "index", 0, "embedding", values)),
                        "usage",
                        Map.of("prompt_tokens", 4, "total_tokens", 4)));
          } else if (path.equals("/v1/chat/completions")) {
            calls.incrementAndGet();
            requestBody.set(body);
            if (fail.get()) {
              status = 503;
              response = "{\"error\":{\"message\":\"fixture outage\",\"type\":\"server_error\"}}";
            } else
              response =
                  "{\"id\":\"chat-fixture\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"generator\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"status\\\":\\\"ok\\\"}\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":4,\"total_tokens\":16}}";
          } else {
            status = 404;
            response = "{}";
          }
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    try {
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      String digest = "sha256:" + "a".repeat(64);
      var models =
          new LiveModels(
              new LiveModels.Config(
                  base + "/v1",
                  "generator",
                  "judge",
                  "embedding",
                  base,
                  digest,
                  "sha256:" + "b".repeat(64),
                  digest,
                  "query: "),
              ObservationRegistry.NOOP,
              new SimpleMeterRegistry());
      var out = models.call(Role.GENERATOR, "JSON only", "Test", 100, 1000);
      assertEquals("ok", Json.tree(out.content()).path("status").asText());
      assertEquals(12, out.inputTokens());
      assertEquals(4, out.outputTokens());
      assertEquals("generator", Json.tree(requestBody.get()).path("model").asText());
      assertEquals(1024, models.embed("Test", true).length);
      fail.set(true);
      assertThrows(
          RuntimeException.class,
          () -> models.call(Role.GENERATOR, "JSON only", "Test", 100, 1000));
      assertEquals(2, calls.get(), "one SDK request per durable attempt");
    } finally {
      server.stop(0);
    }
  }
}
