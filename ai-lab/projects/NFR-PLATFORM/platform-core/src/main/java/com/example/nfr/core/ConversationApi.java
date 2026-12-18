package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/sessions")
public class ConversationApi {
  private final ConversationStore conversations;
  private final RunStore runs;
  private final TransactionTemplate tx;

  public ConversationApi(ConversationStore conversations, RunStore runs, TransactionTemplate tx) {
    this.conversations = conversations;
    this.runs = runs;
    this.tx = tx;
  }

  public record AppendRun(String runId, long expectedVersion, String question) {}

  @PostMapping("/{id}/turns")
  public Object append(
      @AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody AppendRun request) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("investigate");
    if (!id.matches("[A-Za-z0-9_-]{1,64}")
        || request.question() == null
        || request.question().length() > 4000) throw new Invalid("INVALID_SESSION_TURN");
    var run = runs.get(who.tenant(), request.runId());
    if (!"COMPLETED".equals(run.get("status")) || !"payment".equals(run.get("domain")))
      throw new Conflict("RUN_NOT_COMPLETED");
    Outcome result = Json.read(run.get("result").toString(), Outcome.class);
    RunInput original = Json.read(run.get("request_payload").toString(), RunInput.class);
    if (!request.question().equals(original.question()))
      throw new Conflict("QUESTION_DOES_NOT_MATCH_RUN");
    return tx.execute(
        s -> {
          long version =
              conversations.append(
                  who.tenant(),
                  id,
                  request.expectedVersion(),
                  request.runId() + ":user",
                  Turn.user(original.question()));
          long next =
              conversations.append(
                  who.tenant(),
                  id,
                  version,
                  request.runId() + ":assistant",
                  new Turn("assistant", Json.write(result.answer()), List.of(), List.of()));
          return Map.of("version", next);
        });
  }

  @GetMapping("/{id}")
  public Object get(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("investigate");
    return conversations.load(who.tenant(), id);
  }
}
