package dev.copilot;

import static dev.copilot.Types.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.document.Document;
import org.springframework.ai.openai.*;
import org.springframework.core.io.ClassPathResource;

/** Offline, fixed oracle-context generation lane. Never writes/retrieves production data. */
public final class OfflineEvaluatorMain {
  public record Case(
      String id,
      Task task,
      String sourceText,
      List<String> expectedFacts,
      List<String> forbiddenClaims,
      String reviewStatus) {}

  public static void main(String[] args) throws Exception {
    require(args.length == 2, "USAGE_INPUT_JSONL_OUTPUT_JSON");
    boolean fixture = "fixture".equals(System.getenv("COPILOT_EVAL_MODE"));
    Ports.Chat chat;
    Ports.Tokens tokens;
    LiveModels.Config cfg = null;
    if (fixture) {
      DemoModels demo = new DemoModels();
      chat = demo;
      tokens = demo;
    } else {
      cfg =
          new LiveModels.Config(
              env("DMR_URL"),
              env("GENERATOR_MODEL"),
              env("JUDGE_MODEL"),
              env("EMBEDDING_MODEL"),
              env("UTILITIES_URL"),
              env("GENERATOR_DIGEST"),
              env("JUDGE_DIGEST"),
              env("EMBEDDING_DIGEST"),
              "Instruct: Retrieve operational policies\nQuery: ");
      var live = new LiveModels(cfg, ObservationRegistry.NOOP, new SimpleMeterRegistry());
      chat = live;
      tokens = live;
    }
    var rows = Files.readAllLines(Path.of(args[0]));
    require(!rows.isEmpty() && rows.size() <= 20, "OFFLINE_MAX_20_CASES");
    List<Object> results = new ArrayList<>();
    for (String row : rows) {
      Case c = Json.read(row, Case.class);
      new Policy().task(c.task());
      text(c.sourceText(), 12000, "ORACLE_EVIDENCE_LIMIT");
      Plan plan = new Policy().plan(c.task());
      Scope scope = new Scope("offline", "reviewed-oracle", 0, 0);
      String hash = Json.sha(c.sourceText());
      var evidence =
          new Evidence(
              "E-oracle",
              "oracle-chunk",
              "oracle-document",
              "oracle-version",
              "v4",
              "Expert oracle proposal",
              "Controls",
              c.sourceText(),
              hash,
              hash,
              List.of("oracle:block:0"),
              List.of(new Locator("MARKDOWN", "oracle:block:0", null, 1, 1, List.of())),
              List.of(c.task().serviceId()));
      List<Evidence> es = List.of(evidence);
      Bundle bundle =
          new Bundle(
              Checks.bundleHash(
                  Json.hash(scope), "oracle-v1", es, List.of(c.task().question()), List.of()),
              Json.hash(scope),
              "oracle-v1",
              es,
              List.of(c.task().question()),
              List.of());
      var payload = new LinkedHashMap<String, Object>();
      payload.put("task", c.task());
      payload.put("plan", plan);
      payload.put("bundle", bundle);
      Map<String, Object> result = new LinkedHashMap<>();
      result.put("id", c.id());
      result.put("mode", chat.mode());
      result.put("labelStatus", c.reviewStatus());
      result.put("experiment", "generation-only with fixed oracle context; no retrieval");
      try {
        Draft draft = ask(chat, tokens, Role.GENERATOR, payload, Draft.class, 1500);
        var candidate =
            new Candidate(
                UUID.randomUUID().toString(),
                Json.hash(draft),
                bundle.hash(),
                Json.hash(c.task()),
                Origin.GENERATOR,
                draft);
        Validation code = new Checks().draft(c.task(), plan, bundle, draft);
        String answer = String.join("\n", draft.claims().stream().map(Claim::text).toList());
        result.put("codeValidation", code);
        result.put(
            "deterministicCorrectness",
            new Evaluation().correctness(answer, c.expectedFacts(), c.forbiddenClaims()));
        result.put("candidate", candidate);
        if (code.pass()) {
          payload.put("candidate", candidate);
          AnswerGrade grade =
              new Checks()
                  .answer(
                      ask(chat, tokens, Role.ANSWER_JUDGE, payload, AnswerGrade.class, 2500),
                      plan,
                      bundle,
                      candidate);
          result.put("semanticJudge", grade);
          result.put("semanticJudgeIsGroundTruth", false);
          if (!fixture) {
            var judge =
                OpenAiChatModel.builder()
                    .options(
                        OpenAiChatOptions.builder()
                            .baseUrl(cfg.dmrUrl())
                            .apiKey("local-boundary-only")
                            .model(cfg.judge())
                            .maxRetries(0)
                            .maxTokens(200)
                            .temperature(0.0)
                            .timeout(java.time.Duration.ofSeconds(30))
                            .build())
                    .build();
            SpringBaselines baseline = new SpringBaselines();
            List<Document> docs = List.of(new Document(c.sourceText()));
            result.put(
                "springRelevancy", baseline.relevance(judge, c.task().question(), docs, answer));
            List<Object> facts = new ArrayList<>();
            require(draft.claims().size() <= 12, "OFFLINE_CLAIM_LIMIT");
            for (Claim claim : draft.claims())
              facts.add(
                  Map.of(
                      "claimId", claim.id(), "result", baseline.facts(judge, docs, claim.text())));
            result.put("springFactChecking", facts);
          }
        }
      } catch (Exception ex) {
        result.put("error", ex instanceof Failure f ? f.code : "MODEL_OR_TRANSPORT_ERROR");
      }
      results.add(result);
    }
    Path out = Path.of(args[1]);
    if (out.getParent() != null) Files.createDirectories(out.getParent());
    Files.writeString(
        out,
        Json.write(
            Map.of(
                "acceptanceGate",
                false,
                "generator",
                chat.identity(Role.GENERATOR),
                "judge",
                chat.identity(Role.ANSWER_JUDGE),
                "cases",
                results)));
    System.out.println("Wrote " + results.size() + " offline oracle-context evaluations to " + out);
  }

  private static <T> T ask(
      Ports.Chat chat, Ports.Tokens tokens, Role role, Object payload, Class<T> type, int max)
      throws Exception {
    String system =
        new ClassPathResource("prompts/" + role.name().toLowerCase(Locale.ROOT) + ".txt")
                .getContentAsString(StandardCharsets.UTF_8)
            + "\n"
            + new BeanOutputConverter<>(type).getFormat();
    String user = Json.write(payload);
    require(tokens.prompt(role, system, user) <= 10000, "OFFLINE_PROMPT_LIMIT");
    var reply = chat.call(role, system, user, max, 30000);
    require(!reply.truncated(), "TRUNCATED_MODEL_OUTPUT");
    return Json.read(reply.content(), type);
  }

  private static String env(String name) {
    String value = System.getenv(name);
    text(value, 1000, "MISSING_" + name);
    return value;
  }
}
