package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public final class Api {
  private final Runs runs;
  private final Workflow workflow;
  private final Reviews reviews;
  private final Release release;
  private final Ingestion ingestion;
  private final Retrieval retrieval;
  private final Knowledge knowledge;
  private final ModelService models;

  public Api(
      Runs r,
      Workflow w,
      Reviews review,
      Release release,
      Ingestion i,
      Retrieval retrieval,
      Knowledge k,
      ModelService m) {
    runs = r;
    workflow = w;
    reviews = review;
    this.release = release;
    ingestion = i;
    this.retrieval = retrieval;
    knowledge = k;
    models = m;
  }

  private Actor actor(Authentication a) {
    return SecurityConfig.actor(a);
  }

  @GetMapping("/api/info")
  public Map<String, Object> info() {
    return Map.of(
        "application",
        "Enterprise Knowledge Copilot",
        "verificationMode",
        models.mode(),
        "policy",
        Policy.VERSION,
        "autoExecution",
        false);
  }

  @PostMapping("/runs")
  public ResponseEntity<?> create(
      Authentication auth, @RequestHeader("Idempotency-Key") String key, @RequestBody Task task) {
    Actor a = actor(auth);
    require(a.has("ANALYST"), "ACCESS_DENIED");
    Runs.Run r = runs.submit(a, key, task, models.mode());
    return ResponseEntity.accepted()
        .body(Map.of("runId", r.id(), "state", r.state(), "revision", r.revision()));
  }

  @GetMapping("/runs/{id}")
  public Map<String, Object> status(Authentication auth, @PathVariable String id) {
    Actor a = actor(auth);
    Runs.Run r = runs.owned(a, id, true);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("runId", id);
    out.put("state", r.state());
    out.put("revision", r.revision());
    out.put("reason", r.reason());
    out.put("budget", r.data().used);
    out.put("reviewId", r.data().reviewId);
    out.put("verificationMode", r.data().verificationMode);
    if (a.principal().equals(r.principal())) out.put("answer", release.read(a, id).orElse(null));
    return out;
  }

  @PostMapping("/runs/{id}/cancel")
  public Map<String, String> cancel(Authentication auth, @PathVariable String id) {
    runs.cancel(actor(auth), id);
    return Map.of("state", runs.get(id).state().name());
  }

  @GetMapping("/runs/{id}/events")
  public SseEmitter events(Authentication auth, @PathVariable String id) {
    runs.owned(actor(auth), id, false);
    var emitter = new SseEmitter(5000L);
    try {
      for (Event e : runs.events(id))
        emitter.send(
            SseEmitter.event()
                .id(Long.toString(e.sequence()))
                .name("progress")
                .data(Map.of("kind", e.kind(), "action", e.action(), "at", e.at())));
      emitter.complete();
    } catch (Exception ex) {
      emitter.completeWithError(ex);
    }
    return emitter;
  }

  private Runs.Run diagnostic(Authentication auth, String id) {
    Actor a = actor(auth);
    require(a.has("REVIEWER") || a.has("ADMIN"), "ACCESS_DENIED");
    var r = runs.owned(a, id, true);
    runs.access.current(r.data().scope);
    if (r.data().bundle != null) {
      knowledge.verify(r.data().scope, r.data().bundle);
      Scope reviewer = runs.access.scope(a);
      for (Evidence e : r.data().bundle.evidence()) runs.access.readable(reviewer, e.documentId());
    }
    return r;
  }

  @GetMapping("/runs/{id}/plans")
  public Object plans(Authentication a, @PathVariable String id) {
    diagnostic(a, id);
    return artifacts(id, "PLAN");
  }

  @GetMapping("/runs/{id}/candidates")
  public Object candidates(Authentication a, @PathVariable String id) {
    diagnostic(a, id);
    return artifacts(id, "CANDIDATE");
  }

  @GetMapping("/runs/{id}/assessments")
  public Object assessments(Authentication a, @PathVariable String id) {
    diagnostic(a, id);
    return artifacts(id, "ASSESSMENT");
  }

  @GetMapping("/runs/{id}/trajectory")
  public Object trajectory(Authentication a, @PathVariable String id) {
    diagnostic(a, id);
    return runs.events(id);
  }

  private Object artifacts(String id, String kind) {
    return runs.artifacts(id, kind).stream()
        .map(m -> Json.read((String) m.get("body"), Map.class))
        .toList();
  }

  @GetMapping("/reviews/{id}")
  public Object review(Authentication auth, @PathVariable String id) {
    Actor a = actor(auth);
    Review r = reviews.visible(a, id);
    RunData d = runs.get(r.runId()).data();
    return Map.of(
        "review",
        r,
        "candidate",
        d.candidate,
        "evidence",
        d.bundle.evidence(),
        "assessment",
        d.answerAssessment,
        "previousCandidates",
        artifacts(r.runId(), "CANDIDATE"));
  }

  @PostMapping("/reviews/{id}/decisions")
  public Object decide(
      Authentication auth, @PathVariable String id, @RequestBody Decision decision) {
    reviews.decide(actor(auth), id, decision);
    return Map.of("status", reviews.get(id).status());
  }

  @PostMapping("/ingestions")
  public ResponseEntity<?> ingest(Authentication auth, @RequestBody IngestRequest request) {
    return ResponseEntity.accepted().body(ingestion.submit(actor(auth), request));
  }

  @GetMapping("/ingestions/{id}")
  public Object ingestStatus(Authentication auth, @PathVariable String id) {
    return ingestion.status(actor(auth), id);
  }

  @PostMapping("/ingestions/{id}/retry")
  public Object retry(Authentication auth, @PathVariable String id) {
    ingestion.retry(actor(auth), id);
    return ingestion.status(actor(auth), id);
  }

  @PostMapping("/search")
  public Object search(Authentication auth, @RequestBody Task task) {
    new Policy().task(task);
    Actor a = actor(auth);
    require(a.has("ANALYST"), "ACCESS_DENIED");
    Scope scope = runs.access.scope(a);
    var counts = new EnumMap<Resource, Integer>(Resource.class);
    return retrieval
        .search(
            scope,
            task,
            List.of(new Policy().plan(task).actions().getFirst().query()),
            new Ports.Meter() {
              public void reserve(Resource r, int n) {
                new Policy().reserve(counts, r, n, false);
              }

              public void event(String name, Object details) {}
            })
        .bundle();
  }

  @PostMapping("/admin/evaluations/corpus")
  public Object evaluationCorpus(Authentication auth, @RequestBody Task task) {
    Actor a = actor(auth);
    require(a.has("ADMIN") && a.has("ANALYST"), "ACCESS_DENIED");
    new Policy().task(task);
    return retrieval.evaluationCorpus(runs.access.scope(a), task);
  }

  @PostMapping("/admin/evaluations/retrieval")
  public Object retrievalDiagnostics(Authentication auth, @RequestBody Task task) {
    Actor a = actor(auth);
    require(a.has("ADMIN") && a.has("ANALYST"), "ACCESS_DENIED");
    Policy policy = new Policy();
    policy.task(task);
    Scope scope = runs.access.scope(a);
    var counts = new EnumMap<Resource, Integer>(Resource.class);
    return retrieval.search(
        scope,
        task,
        List.of(policy.plan(task).actions().getFirst().query()),
        new Ports.Meter() {
          public void reserve(Resource r, int n) {
            policy.reserve(counts, r, n, false);
          }

          public void event(String name, Object details) {}
        });
  }

  @GetMapping("/runs/{id}/evaluation")
  public Object evaluateTrajectory(Authentication auth, @PathVariable String id) {
    diagnostic(auth, id);
    return new Evaluation().trajectory(runs.events(id));
  }

  @GetMapping("/citations/{id}")
  public Object citation(Authentication auth, @PathVariable String id) {
    int split = id.indexOf(':');
    require(split > 0, "NOT_FOUND");
    String runId = id.substring(0, split);
    Actor a = actor(auth);
    Runs.Run r = runs.owned(a, runId, true);
    knowledge.verify(r.data().scope, r.data().bundle);
    String evidenceId = id.substring(split + 1);
    Evidence e =
        r.data().bundle.evidence().stream()
            .filter(x -> x.id().equals(evidenceId))
            .findFirst()
            .orElseThrow(() -> new Failure("NOT_FOUND"));
    runs.access.readable(runs.access.scope(a), e.documentId());
    require(
        a.has("REVIEWER")
            || runs.db.jdbc.queryForObject(
                    "SELECT count(*) FROM release_record WHERE run_id=?", Integer.class, runId)
                == 1,
        "NOT_RELEASED");
    return e;
  }

  public record Clarification(long expectedRevision, Task task) {}

  @PostMapping("/runs/{id}/clarification")
  public Object clarify(
      Authentication auth, @PathVariable String id, @RequestBody Clarification request) {
    Actor a = actor(auth);
    new Policy().task(request.task());
    runs.db.tx(
        () -> {
          Runs.Run r = runs.owned(a, id, false);
          r = runs.lock(id);
          require(
              r.state() == State.AWAITING_INPUT && r.revision() == request.expectedRevision(),
              "RUN_REVISION_CONFLICT");
          RunData d = r.data();
          require(d.clarificationCount < 2, "CLARIFICATION_LIMIT");
          require(
              d.task.type() == request.task().type()
                  && d.task.serviceId().equals(request.task().serviceId()),
              "NEW_OBJECTIVE_REQUIRES_LINKED_RUN");
          runs.access.current(d.scope);
          long wait = r.waitMs() + runs.clock.millis() - r.updatedAt();
          require(wait <= Policy.WAIT_MS, "WAIT_EXPIRED");
          d.task = request.task();
          d.plan = null;
          d.bundle = null;
          d.candidate = null;
          d.evidenceAssessment = null;
          d.codeAssessment = null;
          d.answerAssessment = null;
          d.evidenceGrade = null;
          d.answerGrade = null;
          d.approvedBinding = null;
          d.queries = new ArrayList<>();
          d.clarificationCount++;
          runs.db.jdbc.update(
              "UPDATE workflow_run SET"
                  + " state='PLANNING',fence=fence+1,revision=revision+1,wait_ms=?,updated_at=?,data=?"
                  + " WHERE id=?",
              wait,
              runs.clock.millis(),
              Json.write(d),
              id);
          runs.event(id, d, "CLARIFICATION", "TASK_REVISED", Map.of("budgetsPreserved", true));
          return null;
        });
    return Map.of("state", "PLANNING");
  }

  public record Feedback(String runId, String comment) {}

  @PostMapping("/feedback")
  public Object feedback(Authentication auth, @RequestBody Feedback body) {
    Actor a = actor(auth);
    runs.owned(a, body.runId(), false);
    text(body.comment(), 2000, "FEEDBACK_LIMIT");
    String id = UUID.randomUUID().toString();
    runs.db.jdbc.update(
        "INSERT INTO feedback VALUES (?,?,?,?,?,'PENDING_REVIEW',?)",
        id,
        body.runId(),
        a.tenant(),
        a.principal(),
        body.comment(),
        runs.clock.millis());
    return Map.of("id", id, "status", "PENDING_REVIEW");
  }

  public record Acl(List<String> readers) {}

  @PutMapping("/admin/documents/{id}/acl")
  public void acl(Authentication a, @PathVariable String id, @RequestBody Acl acl) {
    runs.access.replaceAcl(actor(a), id, acl.readers());
  }

  @DeleteMapping("/admin/versions/{id}")
  public void withdraw(Authentication a, @PathVariable String id) {
    knowledge.withdraw(actor(a), id);
  }

  public record Principal(String principal) {}

  @PostMapping("/admin/principals")
  public void register(Authentication auth, @RequestBody Principal p) {
    Actor a = actor(auth);
    require(a.has("ADMIN"), "ACCESS_DENIED");
    runs.access.register(a.tenant(), p.principal());
  }

  @RestControllerAdvice
  static class Errors {
    @ExceptionHandler(Failure.class)
    ResponseEntity<?> failure(Failure f) {
      int status =
          f.code.equals("NOT_FOUND")
              ? 404
              : f.code.equals("ACCESS_DENIED")
                  ? 403
                  : f.code.contains("CAPACITY")
                      ? 429
                      : f.code.contains("CONFLICT")
                              || f.code.startsWith("STALE")
                              || f.code.contains("CHANGED")
                          ? 409
                          : 400;
      return ResponseEntity.status(status).body(Map.of("code", f.code));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<?> other(Exception e) {
      return ResponseEntity.status(500).body(Map.of("code", "INTERNAL_ERROR"));
    }
  }
}
