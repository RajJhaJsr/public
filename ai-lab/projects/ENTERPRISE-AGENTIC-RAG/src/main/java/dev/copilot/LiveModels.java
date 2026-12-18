package dev.copilot;

import static dev.copilot.Types.*;

import io.github.resilience4j.circuitbreaker.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.*;

/** Local-only adapters. SDK retries are disabled: every attempt belongs to the durable ledger. */
public final class LiveModels
    implements Ports.Chat, Ports.Embeddings, Ports.Reranker, Ports.Tokens {
  public record Config(
      String dmrUrl,
      String generator,
      String judge,
      String embedding,
      String utilitiesUrl,
      String generatorDigest,
      String judgeDigest,
      String embeddingDigest,
      String embeddingPrefix) {}

  private final Config config;
  private final Map<Role, ChatClient> clients = new EnumMap<>(Role.class);
  private final OpenAiEmbeddingModel embeddings;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(3))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final Semaphore chatCapacity = new Semaphore(2),
      queryCapacity = new Semaphore(4),
      ingestCapacity = new Semaphore(1);
  private final CircuitBreaker breaker =
      CircuitBreaker.of(
          "local-chat",
          CircuitBreakerConfig.custom()
              .minimumNumberOfCalls(5)
              .slidingWindowSize(10)
              .waitDurationInOpenState(Duration.ofSeconds(20))
              .build());

  public LiveModels(Config c, ObservationRegistry observation, MeterRegistry meters) {
    config = c;
    require(
        !c.generator().equals(c.judge()) && !c.generatorDigest().equals(c.judgeDigest()),
        "SEPARATE_JUDGE_REQUIRED");
    for (String digest : List.of(c.generatorDigest(), c.judgeDigest(), c.embeddingDigest()))
      require(digest.matches("sha256:[a-f0-9]{64}"), "PIN_MODEL_DIGEST");
    local(c.dmrUrl());
    local(c.utilitiesUrl());
    for (Role role : Role.values()) {
      String model = judge(role) ? c.judge() : c.generator();
      ChatModel m =
          OpenAiChatModel.builder()
              .options(
                  OpenAiChatOptions.builder()
                      .baseUrl(c.dmrUrl())
                      .apiKey("local-boundary-only")
                      .model(model)
                      .maxRetries(0)
                      .timeout(Duration.ofSeconds(30))
                      .temperature(0.0)
                      .build())
              .observationRegistry(observation)
              .meterRegistry(meters)
              .build();
      clients.put(role, ChatClient.create(m, observation));
    }
    embeddings =
        OpenAiEmbeddingModel.builder()
            .options(
                OpenAiEmbeddingOptions.builder()
                    .baseUrl(c.dmrUrl())
                    .apiKey("local-boundary-only")
                    .model(c.embedding())
                    .dimensions(1024)
                    .maxRetries(0)
                    .timeout(Duration.ofSeconds(15))
                    .build())
            .observationRegistry(observation)
            .build();
  }

  static void local(String value) {
    URI u = URI.create(value);
    String h = u.getHost();
    require(
        (u.getScheme().equals("http") || u.getScheme().equals("https"))
            && h != null
            && u.getUserInfo() == null,
        "ENDPOINT_FORMAT");
    require(
        h.equals("localhost")
            || h.equals("127.0.0.1")
            || h.equals("::1")
            || h.endsWith(".internal")
            || !h.contains("."),
        "LOCAL_ENDPOINT_REQUIRED");
  }

  private boolean judge(Role r) {
    return r == Role.EVIDENCE_JUDGE || r == Role.ANSWER_JUDGE;
  }

  @Override
  public String mode() {
    return "LIVE_LOCAL_UNCALIBRATED";
  }

  @Override
  public String identity(Role r) {
    return (judge(r) ? config.judge() : config.generator())
        + "@"
        + (judge(r) ? config.judgeDigest() : config.generatorDigest());
  }

  @Override
  public ModelReply call(Role role, String system, String user, int limit, long timeout) {
    require(chatCapacity.tryAcquire(), "MODEL_CAPACITY");
    try {
      return breaker.executeSupplier(
          () -> {
            var format =
                OpenAiChatModel.ResponseFormat.builder()
                    .type(OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT)
                    .build();
            var response =
                clients
                    .get(role)
                    .prompt()
                    .system(system)
                    .user(user)
                    .options(
                        OpenAiChatOptions.builder()
                            .temperature(0.0)
                            .maxTokens(limit)
                            .maxRetries(0)
                            .timeout(Duration.ofMillis(Math.min(30000, timeout)))
                            .responseFormat(format))
                    .call()
                    .chatResponse();
            require(response != null && response.getResult() != null, "EMPTY_MODEL_RESPONSE");
            var out = response.getResult().getOutput();
            require(out.getToolCalls().isEmpty(), "HIDDEN_TOOL_CALL_FORBIDDEN");
            var usage = response.getMetadata().getUsage();
            return new ModelReply(
                out.getText(),
                usage == null ? null : usage.getPromptTokens(),
                usage == null ? null : usage.getCompletionTokens(),
                response.getMetadata().getModel(),
                "length".equals(response.getResult().getMetadata().getFinishReason()));
          });
    } finally {
      chatCapacity.release();
    }
  }

  @Override
  public float[] embed(String text, boolean query) {
    Semaphore gate = query ? queryCapacity : ingestCapacity;
    require(gate.tryAcquire(), "EMBEDDING_CAPACITY");
    try {
      String input = query ? config.embeddingPrefix() + text : text;
      require(text("embedding", input) <= 8192, "EMBEDDING_INPUT_LIMIT");
      float[] vector = embeddings.embed(input);
      Retrieval.vector(vector, 1024);
      return vector;
    } finally {
      gate.release();
    }
  }

  @Override
  public int dimensions() {
    return 1024;
  }

  @Override
  public String contract() {
    return "qwen3-embedding-1024:"
        + config.embeddingDigest()
        + ":"
        + Json.sha(config.embeddingPrefix());
  }

  private com.fasterxml.jackson.databind.JsonNode post(String path, Object payload) {
    try {
      var req =
          HttpRequest.newBuilder(URI.create(config.utilitiesUrl() + path))
              .timeout(Duration.ofSeconds(15))
              .header("Content-Type", "application/json")
              .POST(HttpRequest.BodyPublishers.ofString(Json.write(payload)))
              .build();
      var res = http.send(req, HttpResponse.BodyHandlers.ofString());
      require(
          res.statusCode() == 200 && res.body().length() < 1000000, "LOCAL_UTILITY_UNAVAILABLE");
      return Json.tree(res.body());
    } catch (Failure e) {
      throw e;
    } catch (Exception e) {
      throw new Failure("LOCAL_UTILITY_UNAVAILABLE", e);
    }
  }

  static int tokenCount(com.fasterxml.jackson.databind.JsonNode n) {
    var count = n.path("tokens");
    require(
        count.isIntegralNumber() && count.canConvertToInt() && count.intValue() > 0,
        "TOKENIZER_CONTRACT");
    return count.intValue();
  }

  @Override
  public int text(String role, String text) {
    return tokenCount(post("/tokens", Map.of("role", role, "text", text)));
  }

  @Override
  public int prompt(Role role, String system, String user) {
    return tokenCount(
        post(
            "/tokens",
            Map.of(
                "role",
                judge(role) ? "judge" : "generator",
                "messages",
                List.of(
                    Map.of("role", "system", "content", system),
                    Map.of("role", "user", "content", user)))));
  }

  @Override
  public List<Double> scores(String query, List<String> passages) {
    require(passages.size() <= 40, "RERANK_PAIR_LIMIT");
    var node = post("/rerank", Map.of("query", query, "passages", passages));
    List<Double> scores = new ArrayList<>();
    node.path("scores").forEach(n -> scores.add(n.doubleValue()));
    return scores;
  }

  @Override
  public String identity() {
    return "local-tokenizers-and-bge-reranker-pinned-manifest";
  }
}
