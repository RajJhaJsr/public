package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;

/** Human edits are new candidates. Approval always binds to completed assessments. */
public final class Reviews {
  private final Runs runs;
  private final Knowledge knowledge;
  private final boolean separation;

  public Reviews(Runs runs, Knowledge knowledge, boolean separation) {
    this.runs = runs;
    this.knowledge = knowledge;
    this.separation = separation;
  }

  public Review open(Runs.Lease l) {
    return runs.db.tx(
        () -> {
          runs.valid(l);
          RunData d = l.data();
          String set =
              Checks.assessmentSet(d.evidenceAssessment, d.codeAssessment, d.answerAssessment);
          String binding = Checks.binding(d.candidate, d.bundle, set);
          var existing =
              runs.db.jdbc.queryForList(
                  "SELECT id FROM review_task WHERE run_id=? AND binding=? AND status='OPEN'",
                  String.class,
                  l.id(),
                  binding);
          if (!existing.isEmpty()) {
            d.reviewId = existing.getFirst();
            return get(d.reviewId);
          }
          String id = UUID.randomUUID().toString();
          runs.db.jdbc.update(
              "UPDATE review_task SET status='SUPERSEDED',revision=revision+1 WHERE run_id=? AND"
                  + " status='OPEN'",
              l.id());
          runs.db.jdbc.update(
              "INSERT INTO review_task VALUES (?,?,0,'OPEN',?,?,?,?,?)",
              id,
              l.id(),
              binding,
              runs.clock.millis() + Math.max(0, Policy.WAIT_MS - runs.get(l.id()).waitMs()),
              d.candidate.hash(),
              d.bundle.hash(),
              set);
          d.reviewId = id;
          runs.event(
              l.id(), d, "REVIEW", "REVIEW_OPENED", Map.of("reviewId", id, "binding", binding));
          return get(id);
        });
  }

  public Review get(String id) {
    var rows =
        runs.db.jdbc.query(
            "SELECT * FROM review_task WHERE id=?",
            (r, n) ->
                new Review(
                    r.getString("id"),
                    r.getString("run_id"),
                    r.getLong("revision"),
                    r.getString("status"),
                    r.getString("binding"),
                    r.getLong("expires_at"),
                    r.getString("candidate_hash"),
                    r.getString("bundle_hash"),
                    r.getString("assessment_set_hash")),
            id);
    require(rows.size() == 1, "NOT_FOUND");
    return rows.getFirst();
  }

  public Review visible(Actor actor, String id) {
    require(actor.has("REVIEWER"), "ACCESS_DENIED");
    Review r = get(id);
    RunData d = runs.owned(actor, r.runId(), true).data();
    runs.access.current(d.scope);
    for (Evidence e : d.bundle.evidence())
      runs.access.readable(runs.access.scope(actor), e.documentId());
    return r;
  }

  public void decide(Actor actor, String reviewId, Decision decision) {
    require(actor.has("REVIEWER"), "ACCESS_DENIED");
    text(decision.reason(), 1000, "REVIEW_REASON");
    runs.db.tx(
        () -> {
          Review review = visible(actor, reviewId);
          Runs.Run run = runs.lock(review.runId());
          runs.db.jdbc.queryForObject(
              "SELECT id FROM review_task WHERE id=? FOR UPDATE", String.class, reviewId);
          review = get(reviewId);
          require(
              run.state() == State.AWAITING_REVIEW
                  && review.status().equals("OPEN")
                  && review.revision() == decision.expectedRevision()
                  && review.binding().equals(decision.binding()),
              "STALE_REVIEW");
          require(
              review.expiresAt() > runs.clock.millis()
                  && runs.clock.millis() - run.createdAt() <= Policy.AGE_MS,
              "REVIEW_EXPIRED");
          require(
              !separation || !actor.principal().equals(run.principal()),
              "SEPARATE_REVIEWER_REQUIRED");
          RunData d = run.data();
          runs.access.lockCurrent(d.scope);
          knowledge.verify(d.scope, d.bundle);
          String set =
              Checks.assessmentSet(d.evidenceAssessment, d.codeAssessment, d.answerAssessment);
          require(
              Checks.binding(d.candidate, d.bundle, set).equals(review.binding()),
              "STALE_REVIEW_BINDING");
          State next;
          switch (decision.action()) {
            case "APPROVE" -> {
              require(decision.editedDraft() == null, "EDIT_REQUIRES_SEPARATE_APPROVAL");
              require(
                  d.validation.pass()
                      && d.answerGrade.verdict() == Verdict.PASS
                      && d.evidenceGrade.verdict() == EvidenceVerdict.SUFFICIENT,
                  "UNVERIFIED_APPROVAL_FORBIDDEN");
              d.approvedBinding = review.binding();
              next = State.RELEASE_PENDING;
            }
            case "EDIT" -> {
              require(decision.editedDraft() != null, "EDIT_REQUIRED");
              new Policy().reserve(d.used, Resource.HUMAN_EDITS, 1, true);
              require(
                  d.used.getOrDefault(Resource.CHAT_ATTEMPTS, 0) < 16
                      && d.used.getOrDefault(Resource.CHAT_TOKENS, 0) < 120000,
                  "REVIEW_BUDGET_EXHAUSTED");
              String hash = Json.hash(decision.editedDraft());
              require(!d.candidateHashes.contains(hash), "UNCHANGED_EDIT");
              d.candidate =
                  new Candidate(
                      UUID.randomUUID().toString(),
                      hash,
                      d.bundle.hash(),
                      Json.hash(d.task),
                      Origin.HUMAN,
                      decision.editedDraft());
              d.candidateHashes.add(hash);
              d.humanPhase = true;
              d.approvedBinding = null;
              d.codeAssessment = null;
              d.answerAssessment = null;
              d.answerGrade = null;
              d.validation = null;
              next = State.VALIDATING_ANSWER;
              runs.db.jdbc.update(
                  "INSERT INTO run_artifact VALUES (?,?,?,?,?,?)",
                  UUID.randomUUID().toString(),
                  run.id(),
                  "CANDIDATE",
                  Json.hash(d.candidate),
                  Json.write(d.candidate),
                  runs.clock.millis());
            }
            case "REJECT" -> {
              next = State.REJECTED;
            }
            case "REQUEST_EVIDENCE" -> {
              require(
                  d.used.getOrDefault(Resource.RETRIEVAL_ROUNDS, 0) < 3, "BUDGET_RETRIEVAL_ROUNDS");
              d.approvedBinding = null;
              next = State.REWRITING_QUERY;
            }
            default -> throw new Failure("UNKNOWN_REVIEW_ACTION");
          }
          long wait = run.waitMs() + Math.max(0, runs.clock.millis() - run.updatedAt());
          require(wait <= Policy.WAIT_MS, "REVIEW_EXPIRED");
          runs.db.jdbc.update(
              "INSERT INTO review_decision VALUES (?,?,?,?,?,?,?)",
              UUID.randomUUID().toString(),
              reviewId,
              actor.principal(),
              decision.action(),
              review.binding(),
              decision.reason(),
              runs.clock.millis());
          runs.db.jdbc.update(
              "UPDATE review_task SET status=?,revision=revision+1 WHERE id=?",
              decision.action(),
              reviewId);
          runs.db.jdbc.update(
              "UPDATE workflow_run SET"
                  + " state=?,revision=revision+1,fence=fence+1,lease_owner=NULL,lease_until=0,wait_ms=?,updated_at=?,data=?"
                  + " WHERE id=?",
              next.name(),
              wait,
              runs.clock.millis(),
              Json.write(d),
              run.id());
          runs.event(
              run.id(),
              d,
              decision.action().equals("APPROVE")
                  ? "APPROVAL"
                  : next.terminal() ? "TERMINAL" : "REVIEW",
              decision.action(),
              Map.of("binding", review.binding(), "reviewer", actor.principal()));
          return null;
        });
  }
}
