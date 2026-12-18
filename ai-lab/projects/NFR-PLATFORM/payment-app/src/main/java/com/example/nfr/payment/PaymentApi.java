package com.example.nfr.payment;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
public class PaymentApi {
  private final RunStore runs;
  private final PaymentLedger ledger;
  private final RequestControls.RateLimiter rate;
  private final ConversationStore conversations;

  public PaymentApi(
      RunStore runs,
      PaymentLedger ledger,
      RequestControls.RateLimiter rate,
      ConversationStore conversations) {
    this.runs = runs;
    this.ledger = ledger;
    this.rate = rate;
    this.conversations = conversations;
  }

  public record Investigation(String question, String sessionId) {}

  @PostMapping("/{id}/investigations")
  public ResponseEntity<?> investigate(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String id,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Investigation body) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("investigate");
    rate.acquire(who.tenant());
    ledger.get(who.tenant(), id);
    if (body.question() == null || body.question().isBlank() || body.question().length() > 4000)
      throw new Invalid("INVALID_QUESTION");
    var history =
        body.sessionId() == null
            ? List.<Turn>of()
            : conversations.load(who.tenant(), body.sessionId());
    String runId = UUID.randomUUID().toString();
    var input =
        new RunInput(
            runId,
            who,
            "payment",
            id,
            body.question(),
            "payment-v1",
            "v1",
            List.of(),
            history,
            Limits.defaults());
    String actual = runs.submit(runId, who, key, "payment", "AgentRun", input, Limits.defaults());
    return ResponseEntity.accepted()
        .header("Location", "/api/runs/" + actual)
        .body(Map.of("runId", actual));
  }

  @GetMapping("/{id}")
  public Payment payment(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("investigate");
    return ledger.get(who.tenant(), id);
  }
}
