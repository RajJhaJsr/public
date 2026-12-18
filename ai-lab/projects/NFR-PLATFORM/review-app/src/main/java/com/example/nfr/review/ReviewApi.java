package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/reviews")
public class ReviewApi {
  private final RunStore runs;
  private final DocumentPipeline pipeline;
  private final RequestControls.RateLimiter rate;

  public ReviewApi(RunStore runs, DocumentPipeline pipeline, RequestControls.RateLimiter rate) {
    this.runs = runs;
    this.pipeline = pipeline;
    this.rate = rate;
  }

  public record ReviewRequest(String supplierId, List<Unit> units) {}

  @PostMapping
  public ResponseEntity<?> review(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @RequestBody ReviewRequest request) {
    return submit(SecurityConfiguration.identity(jwt), key, request.supplierId(), request.units());
  }

  @PostMapping(
      value = "/document",
      consumes = {"application/pdf", "text/plain"})
  public ResponseEntity<?> document(
      @AuthenticationPrincipal Jwt jwt,
      @RequestHeader("Idempotency-Key") String key,
      @RequestHeader("Content-Type") String type,
      @RequestParam String supplierId,
      @RequestBody byte[] content) {
    var units =
        type.startsWith("application/pdf")
            ? pipeline.pdf(content)
            : pipeline.text(new String(content, java.nio.charset.StandardCharsets.UTF_8));
    return submit(SecurityConfiguration.identity(jwt), key, supplierId, units);
  }

  private ResponseEntity<?> submit(Identity who, String key, String supplier, List<Unit> units) {
    who.require("review");
    rate.acquire(who.tenant());
    if (supplier == null || !supplier.matches("[A-Za-z0-9_-]{1,80}"))
      throw new Invalid("INVALID_SUPPLIER");
    DocumentPipeline.validate(units);
    String id = UUID.randomUUID().toString();
    var limits = new Limits(128, 200, 500000, 2500000, 1800, 600);
    var input = new ReviewInput(id, who, supplier, units, 4, limits);
    String actual = runs.submit(id, who, key, "contract", "ContractReview", input, limits);
    return ResponseEntity.accepted()
        .header("Location", "/api/runs/" + actual)
        .body(Map.of("runId", actual));
  }
}
