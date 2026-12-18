package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** Bounded RAG: one model call, no tools, explicit source version and access scope. */
@RestController
@RequestMapping("/api/answers")
public class AnswerApi {
  private final KnowledgeStore knowledge;
  private final RunStore runs;
  private final RequestControls.RateLimiter rate;

  public AnswerApi(KnowledgeStore knowledge, RunStore runs, RequestControls.RateLimiter rate) {
    this.knowledge = knowledge;
    this.runs = runs;
    this.rate = rate;
  }

  public record Question(String question, String scope, String version) {}

  @PostMapping
  public ResponseEntity<?> answer(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Question request) {
    if (request.scope() == null || request.version() == null)
      throw new Invalid("MISSING_SCOPE_OR_VERSION");
    var who = SecurityConfiguration.identity(jwt);
    who.require(request.scope());
    rate.acquire(who.tenant());
    if (!Set.of("investigate", "review").contains(request.scope())
        || request.question() == null
        || request.question().length() > 512) throw new Invalid("INVALID_QUESTION");
    var evidence = knowledge.search(who, request.scope(), request.version(), request.question());
    if (evidence.isEmpty()) throw new Invalid("NO_APPROVED_EVIDENCE");
    String id = UUID.randomUUID().toString();
    var limits = new Limits(1, 0, 12000, 100000, 60, 60);
    var input =
        new RunInput(
            id,
            who,
            "answer",
            "policy",
            request.question(),
            "answer-v1",
            request.version(),
            evidence,
            List.of(),
            limits);
    String actual = runs.submit(id, who, key, "answer", "AgentRun", input, limits);
    return ResponseEntity.accepted()
        .body(
            Map.of(
                "runId",
                actual,
                "pattern",
                "AUGMENTED_LLM",
                "routingReason",
                "BOUNDED_POLICY_QUESTION"));
  }
}
