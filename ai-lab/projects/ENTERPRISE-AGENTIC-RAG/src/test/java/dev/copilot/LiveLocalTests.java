package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "RUN_LIVE_MODEL_TESTS", matches = "true")
class LiveLocalTests {
  private LiveModels models() {
    return new LiveModels(
        new LiveModels.Config(
            env("DMR_URL"),
            env("GENERATOR_MODEL"),
            env("JUDGE_MODEL"),
            env("EMBEDDING_MODEL"),
            env("UTILITIES_URL"),
            env("GENERATOR_DIGEST"),
            env("JUDGE_DIGEST"),
            env("EMBEDDING_DIGEST"),
            "Instruct: Retrieve operational policies\nQuery: "),
        ObservationRegistry.NOOP,
        new SimpleMeterRegistry());
  }

  private String env(String name) {
    String value = System.getenv(name);
    assertNotNull(value, "Missing " + name);
    return value;
  }

  @Test
  void actualEmbeddingContractAndReranker() {
    var m = models();
    Retrieval.vector(m.embed("approval before restart", true), 1024);
    assertEquals(
        2,
        m.scores(
                "restart approval",
                java.util.List.of("Lead approval is required", "Weather is sunny"))
            .size());
  }

  @Test
  void actualDmrStructuredOutputAndSeparateJudge() {
    var m = models();
    assertNotEquals(m.identity(Role.GENERATOR), m.identity(Role.ANSWER_JUDGE));
    var reply =
        m.call(
            Role.GENERATOR,
            "Return only JSON with key status and value ok.",
            "Test local contract",
            100,
            30000);
    assertFalse(reply.truncated());
    assertEquals("ok", Json.tree(reply.content()).path("status").asText());
    assertTrue(m.prompt(Role.GENERATOR, "system", "hello") > 0);
  }
}
