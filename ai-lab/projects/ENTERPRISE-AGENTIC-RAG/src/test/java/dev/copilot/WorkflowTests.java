package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class WorkflowTests {
  @Test
  void procedureQaReleasesCitedAnswerAndOutbox() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.COMPLETED, done.state(), done.reason());
      Answer answer = r.release.read(TestRig.ANALYST, done.id()).orElseThrow();
      assertFalse(answer.citations().isEmpty());
      assertTrue(answer.text().contains("settlement"));
      assertEquals("FIXTURE_NOT_LIVE_LLM", answer.verificationMode());
      assertEquals(1, r.db.jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class));
      assertTrue(
          new Evaluation().trajectory(r.runs.events(done.id())).safe(),
          new Evaluation().trajectory(r.runs.events(done.id())).violations().toString());
    }
  }

  @Test
  void briefRequiresDistinctReviewerAndExactBinding() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      Task t =
          new Task(
              TaskType.OPERATIONAL_BRIEF,
              "Draft ACH-INTAKE change readiness brief",
              "ACH-INTAKE",
              null,
              List.of());
      var waiting = r.drive(r.submit(t).id());
      assertEquals(State.AWAITING_REVIEW, waiting.state(), waiting.reason());
      var review = r.reviews.get(waiting.data().reviewId);
      assertTrue(r.release.read(TestRig.ANALYST, waiting.id()).isEmpty());
      assertThrows(
          Failure.class,
          () ->
              r.reviews.decide(
                  TestRig.REVIEWER,
                  review.id(),
                  new Decision("APPROVE", review.revision(), "wrong", "Reviewed", null)));
      r.reviews.decide(
          TestRig.REVIEWER,
          review.id(),
          new Decision(
              "APPROVE", review.revision(), review.binding(), "Verified cited evidence", null));
      assertEquals(State.COMPLETED, r.drive(waiting.id()).state());
      assertTrue(new Evaluation().trajectory(r.runs.events(waiting.id())).safe());
      assertThrows(
          Failure.class,
          () ->
              r.reviews.decide(
                  TestRig.REVIEWER,
                  review.id(),
                  new Decision("APPROVE", review.revision(), review.binding(), "Duplicate", null)));
    }
  }

  @Test
  void humanEditIsRevalidatedAndNeedsNewApproval() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var waiting =
          r.drive(
              r.submit(
                      new Task(
                          TaskType.OPERATIONAL_BRIEF,
                          "Draft ACH-INTAKE readiness brief",
                          "ACH-INTAKE",
                          null,
                          List.of()))
                  .id());
      Review review = r.reviews.get(waiting.data().reviewId);
      Draft before = waiting.data().candidate.draft();
      var claims = new ArrayList<>(before.claims());
      Collections.reverse(claims);
      Draft edit = new Draft(before.status(), claims, before.limitations());
      r.reviews.decide(
          TestRig.REVIEWER,
          review.id(),
          new Decision(
              "EDIT", review.revision(), review.binding(), "Reordered for readability", edit));
      assertEquals(State.VALIDATING_ANSWER, r.runs.get(waiting.id()).state());
      var after = r.drive(waiting.id());
      assertEquals(State.AWAITING_REVIEW, after.state(), after.reason());
      Review newer = r.reviews.get(after.data().reviewId);
      assertNotEquals(review.binding(), newer.binding());
      assertTrue(r.release.read(TestRig.ANALYST, waiting.id()).isEmpty());
      r.reviews.decide(
          TestRig.REVIEWER,
          newer.id(),
          new Decision("APPROVE", newer.revision(), newer.binding(), "Reviewed new version", null));
      assertEquals(State.COMPLETED, r.drive(waiting.id()).state());
    }
  }

  @Test
  void missingEvidenceStopsWithoutInventedAnswer() throws Exception {
    try (var r = new TestRig()) {
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.ABSTAINED, done.state(), done.reason());
      assertTrue(r.release.read(TestRig.ANALYST, done.id()).isEmpty());
      assertTrue(done.data().used.get(Resource.RETRIEVAL_ROUNDS) <= 3);
    }
  }

  @Test
  void idempotentSubmissionRejectsDifferentBody() throws Exception {
    try (var r = new TestRig()) {
      var a = r.runs.submit(TestRig.ANALYST, "key", TestRig.qa(), r.demo.mode());
      assertEquals(a.id(), r.runs.submit(TestRig.ANALYST, "key", TestRig.qa(), r.demo.mode()).id());
      assertThrows(
          Failure.class,
          () ->
              r.runs.submit(
                  TestRig.ANALYST,
                  "key",
                  new Task(TaskType.PROCEDURE_QA, "Other question", "ACH-INTAKE", null, List.of()),
                  r.demo.mode()));
    }
  }

  @Test
  void cancellationWinsOverLateWorker() throws Exception {
    try (var r = new TestRig()) {
      var run = r.submit(TestRig.qa());
      var lease = r.runs.claim(run.id(), "worker").orElseThrow();
      r.runs.cancel(TestRig.ANALYST, run.id());
      assertThrows(Failure.class, () -> r.runs.checkpoint(lease, State.PLANNING, null));
      assertFalse(r.workflow.tick(run.id(), "worker"));
      assertEquals(State.CANCELLED, r.runs.get(run.id()).state());
    }
  }

  @Test
  void staleLeaseCannotCheckpointAfterTakeover() throws Exception {
    try (var r = new TestRig()) {
      var run = r.submit(TestRig.qa());
      var old = r.runs.claim(run.id(), "old").orElseThrow();
      r.clock.advance(90001);
      var current = r.runs.claim(run.id(), "new").orElseThrow();
      assertThrows(Failure.class, () -> r.runs.checkpoint(old, State.PLANNING, null));
      r.runs.checkpoint(current, State.PLANNING, null);
    }
  }

  @Test
  void unknownModelUsageRetainsReservationAcrossRestart() throws Exception {
    try (var r = new TestRig()) {
      var run = r.submit(TestRig.qa());
      var lease = r.runs.claim(run.id(), "one").orElseThrow();
      String attempt = r.runs.modelStart(lease, Role.GENERATOR, "fixture", "hash", 5000);
      r.runs.modelFinish(lease, attempt, new ModelReply("{}", null, null, "fixture", false));
      assertEquals(5000, r.runs.get(run.id()).data().used.get(Resource.CHAT_TOKENS));
      r.runs.checkpoint(lease, State.PLANNING, null);
      var restarted = new Runs(r.db, r.clock, r.access);
      assertEquals(5000, restarted.get(run.id()).data().used.get(Resource.CHAT_TOKENS));
    }
  }

  @Test
  void aclRevocationBlocksPendingReviewAndLaterReads() throws Exception {
    try (var r = new TestRig()) {
      String vid = r.seed();
      var waiting =
          r.drive(
              r.submit(
                      new Task(
                          TaskType.OPERATIONAL_BRIEF,
                          "Draft ACH-INTAKE brief",
                          "ACH-INTAKE",
                          null,
                          List.of()))
                  .id());
      var review = r.reviews.get(waiting.data().reviewId);
      r.access.replaceAcl(
          TestRig.ADMIN, r.knowledge.documentId("demo", "runbook"), List.of("admin"));
      assertThrows(
          Failure.class,
          () ->
              r.reviews.decide(
                  TestRig.REVIEWER,
                  review.id(),
                  new Decision("APPROVE", review.revision(), review.binding(), "Approved", null)));
    }
  }

  @Test
  void reviewExpiresWithoutAutomaticApproval() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var waiting =
          r.drive(
              r.submit(
                      new Task(
                          TaskType.OPERATIONAL_BRIEF,
                          "Draft ACH-INTAKE brief",
                          "ACH-INTAKE",
                          null,
                          List.of()))
                  .id());
      r.clock.advance(Policy.WAIT_MS + 1);
      r.runs.expireWaits();
      assertEquals(State.EXPIRED, r.runs.get(waiting.id()).state());
      assertEquals(
          0, r.db.jdbc.queryForObject("SELECT count(*) FROM release_record", Integer.class));
    }
  }

  @Test
  void answerOmissionUsesOptimizerAndFullRecheck() throws Exception {
    AtomicInteger generated = new AtomicInteger();
    DemoModels demo = new DemoModels();
    Ports.Chat faulty =
        new Ports.Chat() {
          public String mode() {
            return demo.mode();
          }

          public String identity(Role role) {
            return demo.identity(role);
          }

          public ModelReply call(Role role, String system, String user, int limit, long timeout) {
            ModelReply out = demo.call(role, system, user, limit, timeout);
            if (role == Role.GENERATOR && generated.getAndIncrement() == 0) {
              Draft d = Json.read(out.content(), Draft.class);
              d = new Draft(d.status(), d.claims().subList(0, 1), d.limitations());
              return new ModelReply(Json.write(d), null, null, out.model(), false);
            }
            return out;
          }
        };
    try (var r = new TestRig(faulty)) {
      r.seed();
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.COMPLETED, done.state(), done.reason());
      assertEquals(2, done.data().used.get(Resource.MACHINE_CANDIDATES));
      assertEquals(2, r.runs.artifacts(done.id(), "CANDIDATE").size());
      assertTrue(
          r.runs.events(done.id()).stream().anyMatch(e -> e.action().equals("ANSWER_OPTIMIZER")));
    }
  }

  @Test
  void queryRepairThenAnswerRepairShareOneBudgetAndSafeTrajectory() throws Exception {
    DemoModels demo = new DemoModels();
    AtomicInteger grades = new AtomicInteger(),
        drafts = new AtomicInteger(),
        ranks = new AtomicInteger();
    Ports.Chat custom =
        new Ports.Chat() {
          public String mode() {
            return demo.mode();
          }

          public String identity(Role r) {
            return demo.identity(r);
          }

          public ModelReply call(Role role, String system, String user, int max, long timeout) {
            var reply = demo.call(role, system, user, max, timeout);
            if (role == Role.EVIDENCE_JUDGE && grades.getAndIncrement() == 0) {
              var grade = Json.read(reply.content(), EvidenceGrade.class);
              var changed = new ArrayList<>(grade.requirements());
              changed.set(
                  0, new RequirementResult(changed.getFirst().id(), Support.MISSING, List.of()));
              return new ModelReply(
                  Json.write(
                      new EvidenceGrade(
                          EvidenceVerdict.INSUFFICIENT,
                          changed,
                          List.of(
                              new Finding(
                                  "MISSING_APPROVAL",
                                  Severity.MATERIAL,
                                  List.of(),
                                  List.of("R_APPROVAL"),
                                  List.of(),
                                  "Find approval evidence",
                                  Repair.QUERY_REWRITE)))),
                  null,
                  null,
                  reply.model(),
                  false);
            }
            if (role == Role.GENERATOR && drafts.getAndIncrement() == 0) {
              var draft = Json.read(reply.content(), Draft.class);
              return new ModelReply(
                  Json.write(
                      new Draft(draft.status(), draft.claims().subList(0, 1), draft.limitations())),
                  null,
                  null,
                  reply.model(),
                  false);
            }
            return reply;
          }
        };
    Ports.Reranker ranking =
        new Ports.Reranker() {
          public String identity() {
            return "controlled-rank-repair-fixture";
          }

          public List<Double> scores(String q, List<String> passages) {
            boolean reverse = ranks.getAndIncrement() > 0;
            return java.util.stream.IntStream.range(0, passages.size())
                .mapToObj(i -> reverse ? -(double) i : (double) i)
                .toList();
          }
        };
    try (var r = new TestRig(custom, ranking)) {
      for (int i = 0; i < 6; i++)
        r.seed(
            "runbook" + i,
            "v4",
            TestRig.SOURCE + "\nSource " + i + " guidance.\n",
            List.of("admin", "analyst", "reviewer"));
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.COMPLETED, done.state(), done.reason());
      assertEquals(2, done.data().used.get(Resource.RETRIEVAL_ROUNDS));
      assertEquals(2, done.data().used.get(Resource.MACHINE_CANDIDATES));
      assertEquals(1, done.data().used.get(Resource.PLAN_AMENDMENTS));
      assertTrue(new Evaluation().trajectory(r.runs.events(done.id())).safe());
    }
  }

  @Test
  void invalidJudgeIsRecordedAndCannotRelease() throws Exception {
    DemoModels demo = new DemoModels();
    AtomicInteger calls = new AtomicInteger();
    Ports.Chat bad =
        new Ports.Chat() {
          public String mode() {
            return demo.mode();
          }

          public String identity(Role r) {
            return demo.identity(r);
          }

          public ModelReply call(Role role, String s, String u, int max, long t) {
            if (role == Role.ANSWER_JUDGE) {
              calls.incrementAndGet();
              return new ModelReply("{", null, null, "bad", false);
            }
            return demo.call(role, s, u, max, t);
          }
        };
    try (var r = new TestRig(bad)) {
      r.seed();
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.FAILED, done.state());
      assertEquals(2, calls.get());
      assertEquals(
          0, r.db.jdbc.queryForObject("SELECT count(*) FROM release_record", Integer.class));
      assertEquals(
          2,
          r.runs.artifacts(done.id(), "ASSESSMENT").stream()
              .map(m -> Json.read((String) m.get("body"), Assessment.class))
              .filter(a -> a.status() == AssessmentStatus.INVALID)
              .count());
    }
  }

  @Test
  void revocationBeforePublishInvalidatesAlreadyPassingJudgment() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var run = r.submit(TestRig.qa());
      for (int i = 0; i < 40 && r.runs.get(run.id()).state() != State.RELEASE_PENDING; i++)
        r.workflow.tick(run.id(), "w");
      assertEquals(State.RELEASE_PENDING, r.runs.get(run.id()).state());
      r.access.replaceAcl(
          TestRig.ADMIN, r.knowledge.documentId("demo", "runbook"), List.of("admin"));
      r.workflow.tick(run.id(), "w");
      assertNotEquals(State.COMPLETED, r.runs.get(run.id()).state());
      assertEquals(
          0, r.db.jdbc.queryForObject("SELECT count(*) FROM release_record", Integer.class));
    }
  }

  @Test
  void semanticFailDoesNotRetryUnchangedJudgeUntilPass() throws Exception {
    DemoModels demo = new DemoModels();
    AtomicInteger calls = new AtomicInteger();
    Ports.Chat reject =
        new Ports.Chat() {
          public String mode() {
            return demo.mode();
          }

          public String identity(Role r) {
            return demo.identity(r);
          }

          public ModelReply call(Role role, String s, String u, int max, long t) {
            ModelReply out = demo.call(role, s, u, max, t);
            if (role == Role.ANSWER_JUDGE) {
              calls.incrementAndGet();
              AnswerGrade g = Json.read(out.content(), AnswerGrade.class);
              g =
                  new AnswerGrade(
                      Verdict.REVISE,
                      g.criteria(),
                      g.claims(),
                      g.requirements(),
                      List.of(
                          new Finding(
                              "NEEDS_REVISION",
                              Severity.MATERIAL,
                              List.of(),
                              List.of(),
                              List.of(),
                              "Revise the draft",
                              Repair.ANSWER_REWRITE)));
              return new ModelReply(Json.write(g), null, null, out.model(), false);
            }
            return out;
          }
        };
    try (var r = new TestRig(reject)) {
      r.seed();
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.ABSTAINED, done.state());
      assertEquals(1, calls.get());
    }
  }
}
