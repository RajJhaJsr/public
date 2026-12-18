package com.example.nfr.payment;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/**
 * Trusted API request types determine the route; ambiguous natural language is left to
 * investigation.
 */
@RestController
@RequestMapping("/api/payment-requests")
public class PaymentRouter {
  private final PaymentApi payments;
  private final AnswerApi answers;

  public PaymentRouter(PaymentApi payments, AnswerApi answers) {
    this.payments = payments;
    this.answers = answers;
  }

  public record Request(String type, String paymentId, String question) {}

  @PostMapping
  public org.springframework.http.ResponseEntity<?> route(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody Request request) {
    if (request.type() == null) throw new Types.Invalid("MISSING_REQUEST_TYPE");
    return switch (request.type()) {
      case "STATUS" ->
          org.springframework.http.ResponseEntity.ok(
              Map.of(
                  "pattern",
                  "AUTHORITATIVE_LOOKUP",
                  "routingReason",
                  "KNOWN_STATUS_REQUEST",
                  "payment",
                  payments.payment(jwt, request.paymentId())));
      case "POLICY" ->
          answers.answer(jwt, key, new AnswerApi.Question(request.question(), "investigate", "v1"));
      case "INVESTIGATE" ->
          payments.investigate(
              jwt,
              request.paymentId(),
              key,
              new PaymentApi.Investigation(request.question(), null));
      default -> throw new Types.Invalid("UNKNOWN_REQUEST_TYPE");
    };
  }
}
