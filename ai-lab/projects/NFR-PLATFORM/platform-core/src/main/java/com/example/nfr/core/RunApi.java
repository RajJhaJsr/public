package com.example.nfr.core;

import java.util.*;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/runs")
public class RunApi {
  private final RunStore runs;
  private final AuditStore audit;
  private final JdbcTemplate db;

  public RunApi(RunStore runs, AuditStore audit, JdbcTemplate db) {
    this.runs = runs;
    this.audit = audit;
    this.db = db;
  }

  @GetMapping("/{id}")
  public Map<String, Object> get(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    return authorized(jwt, id);
  }

  @GetMapping("/{id}/budget")
  public Object budget(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    authorized(jwt, id);
    return db.queryForMap("select * from run_budget where run_id=?", id.split("--unit--")[0]);
  }

  @GetMapping("/{id}/audit")
  public Object audit(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("review");
    runs.get(who.tenant(), id);
    return Map.of(
        "chainValid", audit.verify(who.tenant(), id), "events", audit.events(who.tenant(), id));
  }

  private Map<String, Object> authorized(Jwt jwt, String id) {
    var who = SecurityConfiguration.identity(jwt);
    if (who.scopes().stream()
        .noneMatch(Set.of("investigate", "review", "approve", "operate")::contains))
      throw new Types.Denied("BUSINESS_ROLE_REQUIRED");
    var run = runs.get(who.tenant(), id);
    if (run.get("domain").toString().startsWith("contract")
        && !who.scopes().contains("review")
        && !who.scopes().contains("operate")) throw new Types.Denied("REVIEW_ROLE_REQUIRED");
    return run;
  }

  public record ApprovalRequest(String proposalHash, String decision, String reason) {}

  @PostMapping("/{id}/approval")
  public ResponseEntity<?> approve(
      @AuthenticationPrincipal Jwt jwt,
      @PathVariable String id,
      @RequestBody ApprovalRequest request) {
    runs.approve(
        SecurityConfiguration.identity(jwt),
        id,
        request.proposalHash(),
        request.decision(),
        request.reason());
    return ResponseEntity.accepted().body(Map.of("status", "RECORDED"));
  }

  public record Feedback(
      String classification, String reason, String editedOutput, Boolean downstreamSuccess) {}

  @PostMapping("/{id}/feedback")
  public ResponseEntity<?> feedback(
      @AuthenticationPrincipal Jwt jwt, @PathVariable String id, @RequestBody Feedback f) {
    runs.feedback(
        SecurityConfiguration.identity(jwt),
        id,
        f.classification(),
        f.reason(),
        f.editedOutput(),
        f.downstreamSuccess());
    return ResponseEntity.accepted().build();
  }

  @PostMapping("/{id}/cancel")
  public ResponseEntity<?> cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    runs.cancel(SecurityConfiguration.identity(jwt), id);
    return ResponseEntity.accepted().build();
  }

  @PostMapping("/{id}/retry-delivery")
  public ResponseEntity<?> redrive(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("operate");
    runs.get(who.tenant(), id);
    db.update(
        "update outbox set state='NEW',attempts=0,available_at=current_timestamp where run_id=? and"
            + " state='DEAD'",
        id);
    audit.append(
        who.tenant(),
        id,
        UUID.randomUUID().toString(),
        "OUTBOX_REDRIVE",
        Map.of("actor", who.subject()));
    return ResponseEntity.accepted().build();
  }
}
