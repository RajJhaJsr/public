package dev.copilot;

import static dev.copilot.Types.*;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.core.io.ClassPathResource;

public final class ModelService {
  private final Ports.Chat chat;
  private final Ports.Tokens tokens;
  private final Runs runs;
  private final Knowledge knowledge;
  private final ObservationRegistry observations;

  public ModelService(
      Ports.Chat chat,
      Ports.Tokens tokens,
      Runs runs,
      Knowledge knowledge,
      ObservationRegistry observations) {
    this.chat = chat;
    this.tokens = tokens;
    this.runs = runs;
    this.knowledge = knowledge;
    this.observations = observations;
  }

  public String mode() {
    return chat.mode();
  }

  public <T> T ask(Runs.Lease l, Role role, Object payload, Class<T> type) {
    runs.check(l);
    if (l.data().bundle != null) knowledge.verify(l.data().scope, l.data().bundle);
    String system = prompt(role) + "\n" + new BeanOutputConverter<>(type).getFormat();
    String user = Json.write(payload);
    int input = tokens.prompt(role, system, user);
    require(input > 0 && input <= 10000, "WHOLE_PROMPT_LIMIT");
    int output =
        switch (role) {
          case PLANNER, QUERY_REWRITER -> 1000;
          case GENERATOR, ANSWER_OPTIMIZER -> 1500;
          default -> 2500;
        };
    String ph = Json.hash(List.of(system, role.name(), "schema-v1"));
    String attempt = runs.modelStart(l, role, chat.identity(role), ph, input + output);
    l.data().lastAttempt = attempt;
    l.data().lastPromptHash = ph;
    runs.artifact(l, "MODEL_INPUT", Map.of("attempt", attempt, "system", system, "user", user));
    ModelReply reply =
        Observation.createNotStarted("copilot.model", observations)
            .lowCardinalityKeyValue("role", role.name())
            .observe(
                () -> chat.call(role, system, user, output, Math.min(30000, runs.remaining(l))));
    require(
        reply != null && reply.content() != null && reply.content().length() <= 60000,
        "MODEL_OUTPUT_LIMIT");
    runs.modelFinish(l, attempt, reply);
    runs.artifact(l, "MODEL_OUTPUT", Map.of("attempt", attempt, "content", reply.content()));
    require(!reply.truncated(), "TRUNCATED_MODEL_OUTPUT");
    require(
        tokens.text(
                role == Role.EVIDENCE_JUDGE || role == Role.ANSWER_JUDGE ? "judge" : "generator",
                reply.content())
            <= output,
        "MODEL_OUTPUT_TOKEN_LIMIT");
    return Json.read(reply.content(), type);
  }

  public Assessment assessment(Runs.Lease l, String kind, Object result, String candidateHash) {
    RunData d = l.data();
    return new Assessment(
        UUID.randomUUID().toString(),
        kind,
        AssessmentStatus.COMPLETE,
        Json.hash(d.task),
        Json.hash(d.plan),
        d.bundle.hash(),
        candidateHash,
        Json.hash(d.scope),
        Policy.VERSION,
        kind.equals("CODE")
            ? "java-validators-v1"
            : chat.identity(kind.equals("EVIDENCE") ? Role.EVIDENCE_JUDGE : Role.ANSWER_JUDGE),
        kind.equals("CODE") ? Json.sha("validators-v1") : d.lastPromptHash,
        kind.equals("CODE") ? "code" : d.lastAttempt,
        Json.hash(result),
        result);
  }

  private String prompt(Role role) {
    try {
      return new ClassPathResource("prompts/" + role.name().toLowerCase(Locale.ROOT) + ".txt")
          .getContentAsString(StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new Failure("PROMPT_MISSING", e);
    }
  }
}
