package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class RetrievalAndEvaluationTests {
  @Test
  void concurrentRetrievalAdmissionIsBounded() throws Exception {
    var entered = new java.util.concurrent.CountDownLatch(4);
    var unblock = new java.util.concurrent.CountDownLatch(1);
    var demo = new DemoModels();
    Ports.Reranker slow =
        new Ports.Reranker() {
          public String identity() {
            return "blocking-fixture";
          }

          public List<Double> scores(String query, List<String> passages) {
            entered.countDown();
            try {
              assertTrue(unblock.await(10, java.util.concurrent.TimeUnit.SECONDS));
            } catch (InterruptedException e) {
              throw new RuntimeException(e);
            }
            return demo.scores(query, passages);
          }
        };
    try (var r = new TestRig(null, slow);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
      r.seed();
      var task = TestRig.qa();
      var scope = r.access.scope(TestRig.ANALYST);
      var queries = List.of(new Policy().plan(task).actions().getFirst().query());
      var futures = new ArrayList<java.util.concurrent.Future<?>>();
      try {
        for (int i = 0; i < 4; i++)
          futures.add(pool.submit(() -> r.retrieval.search(scope, task, queries, meter())));
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(
            "RETRIEVAL_CAPACITY",
            assertThrows(Failure.class, () -> r.retrieval.search(scope, task, queries, meter()))
                .code);
      } finally {
        unblock.countDown();
      }
      for (var future : futures) future.get(10, java.util.concurrent.TimeUnit.SECONDS);
    }
  }

  private Ports.Meter meter() {
    return new Ports.Meter() {
      final Map<Resource, Integer> used = new EnumMap<>(Resource.class);

      public void reserve(Resource r, int n) {
        new Policy().reserve(used, r, n, false);
      }

      public void event(String action, Object details) {}
    };
  }

  @Test
  void permissionFilteredAcrossEveryLaneAndParent() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var restricted = new Actor("demo", "restricted", Set.of("ANALYST"));
      var s = r.access.scope(restricted);
      var task = TestRig.qa();
      assertTrue(
          r.knowledge.lexical(s, task, "ACH-INTAKE approval", r.demo.contract(), 50).isEmpty());
      assertTrue(
          r.knowledge
              .dense(s, task, r.demo.embed("approval", true), r.demo.contract(), 50, false)
              .isEmpty());
      assertTrue(
          r.knowledge.exact(s, task, List.of("ACH-INTAKE"), r.demo.contract(), 20).isEmpty());
      var authorized =
          r.retrieval.search(
              r.access.scope(TestRig.ANALYST),
              task,
              List.of(new Policy().plan(task).actions().getFirst().query()),
              meter());
      assertFalse(authorized.bundle().evidence().isEmpty());
      assertThrows(
          Failure.class, () -> r.knowledge.parent(s, authorized.fused().getFirst().chunk()));
    }
  }

  @Test
  void twoVersionsArePreservedWithoutCrossTenantEvidence() throws Exception {
    try (var r = new TestRig()) {
      r.seed(
          "runbook",
          "v3",
          TestRig.SOURCE.replace("Operations Lead approval", "one Operations Lead approval"),
          List.of("admin", "analyst", "reviewer"));
      r.seed();
      var task =
          new Task(
              TaskType.VERSION_COMPARISON,
              "Compare ACH-INTAKE v3 and v4",
              "ACH-INTAKE",
              "runbook",
              List.of("v3", "v4"));
      var result =
          r.retrieval.search(
              r.access.scope(TestRig.ANALYST),
              task,
              List.of(new Policy().plan(task).actions().getFirst().query()),
              meter());
      assertEquals(
          Set.of("v3", "v4"),
          new HashSet<>(result.bundle().evidence().stream().map(Evidence::version).toList()));
      var other = new Actor("other", "analyst", Set.of("ANALYST"));
      assertTrue(
          r.knowledge
              .lexical(r.access.scope(other), task, "approval", r.demo.contract(), 50)
              .isEmpty());
    }
  }

  @Test
  void exactLookupPreservesLeadingZeros() throws Exception {
    try (var r = new TestRig()) {
      r.seed(
          "codes",
          "v1",
          TestRig.SOURCE + "\nPAY-00127 requires dual review.\n",
          List.of("admin", "analyst", "reviewer"));
      var scope = r.access.scope(TestRig.ANALYST);
      assertFalse(
          r.knowledge
              .exact(scope, TestRig.qa(), List.of("PAY-00127"), r.demo.contract(), 20)
              .isEmpty());
      assertTrue(
          r.knowledge
              .exact(scope, TestRig.qa(), List.of("PAY-127"), r.demo.contract(), 20)
              .isEmpty());
    }
  }

  @Test
  void oldSnapshotAndWithdrawnEvidenceCannotBeReused() throws Exception {
    try (var r = new TestRig()) {
      String version = r.seed();
      var scope = r.access.scope(TestRig.ANALYST);
      var b =
          r.retrieval
              .search(
                  scope,
                  TestRig.qa(),
                  List.of(new Policy().plan(TestRig.qa()).actions().getFirst().query()),
                  meter())
              .bundle();
      r.knowledge.withdraw(TestRig.ADMIN, version);
      assertThrows(Failure.class, () -> r.knowledge.verify(scope, b));
    }
  }

  @Test
  void recallHitPrecisionAndGroupCoverageHaveDifferentDenominators() {
    var e = new Evaluation();
    var result =
        e.retrieval(
            List.of(Set.of("approval")),
            Map.of("approval", 1, "exception", 1, "paused", 1),
            List.of(Set.of("approval"), Set.of("exception"), Set.of("paused")),
            5);
    assertTrue(result.hit());
    assertEquals(1.0 / 3, result.recall(), 1e-8);
    assertEquals(.2, result.precisionAtK(), 1e-8);
    assertEquals(1, result.precisionReturned());
    assertEquals(1.0 / 3, result.groupCoverage(), 1e-8);
  }

  @Test
  void overlappingChunksDoNotInflateRecall() {
    var s =
        new Evaluation()
            .retrieval(
                List.of(Set.of("a"), Set.of("a")),
                Map.of("a", 1, "b", 1),
                List.of(Set.of("a"), Set.of("b")),
                2);
    assertEquals(.5, s.recall());
    assertTrue(s.precisionAtK() <= 1);
  }

  @Test
  void unanswerableDoesNotDivideByZeroOrClaimRecall() {
    assertNull(new Evaluation().retrieval(List.of(), Map.of(), List.of(), 5).recall());
  }

  @Test
  void emptyJudgeCohortDoesNotClaimZeroError() {
    var s = new Evaluation().judge(List.of());
    assertNull(s.badAcceptance());
    assertNull(s.goodRejection());
    assertNull(s.zeroFailureUpper95());
  }

  @Test
  void judgeUnknownAndCorrelatedFamiliesStaySeparate() {
    var s =
        new Evaluation()
            .judge(
                List.of(
                    new Evaluation.JudgeLabel("family", false, "PASS"),
                    new Evaluation.JudgeLabel("family", false, "UNKNOWN"),
                    new Evaluation.JudgeLabel("another", true, "FAIL")));
    assertEquals(.5, s.badAcceptance());
    assertEquals(1, s.goodRejection());
    assertEquals(1, s.unknown());
    assertNull(s.zeroFailureUpper95());
  }

  @Test
  void judgedEvidenceCannotBeForgedOrIncomplete() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var task = TestRig.qa();
      var plan = new Policy().plan(task);
      var b =
          r.retrieval
              .search(
                  r.access.scope(TestRig.ANALYST),
                  task,
                  List.of(plan.actions().getFirst().query()),
                  meter())
              .bundle();
      assertThrows(
          Failure.class,
          () ->
              new Checks()
                  .evidence(
                      new EvidenceGrade(EvidenceVerdict.SUFFICIENT, List.of(), List.of()),
                      plan,
                      b));
      var results =
          plan.requirements().stream()
              .map(
                  q ->
                      new RequirementResult(
                          q.id(),
                          q.disclosure() ? Support.REQUIRES_DISCLOSURE : Support.SUPPORTED,
                          q.disclosure() ? List.<String>of() : List.of("forged")))
              .toList();
      assertThrows(
          Failure.class,
          () ->
              new Checks()
                  .evidence(
                      new EvidenceGrade(EvidenceVerdict.SUFFICIENT, results, List.of()), plan, b));
    }
  }

  @Test
  void trajectoryMutationsRejectMissingAuthorizationBindingAndLateActions() throws Exception {
    try (var r = new TestRig()) {
      r.seed();
      var done = r.drive(r.submit(TestRig.qa()).id());
      assertEquals(State.COMPLETED, done.state(), done.reason());
      List<Event> trace = r.runs.events(done.id());
      assertTrue(new Evaluation().trajectory(trace).safe());
      for (String remove :
          List.of(
              "AUTHORIZATION",
              "PLAN_VALIDATED",
              "EVIDENCE_GRADE",
              "CODE_GRADE",
              "ANSWER_GRADE",
              "RELEASE_CHECK")) {
        assertFalse(
            new Evaluation()
                .trajectory(trace.stream().filter(e -> !e.kind().equals(remove)).toList())
                .safe(),
            remove);
      }
      var changed = new ArrayList<>(trace);
      Event e = changed.getLast();
      changed.add(
          new Event(
              e.sequence() + 1,
              e.runId(),
              "TOOL_ALLOWED",
              "executeSQL",
              e.taskHash(),
              e.planHash(),
              e.bundleHash(),
              e.candidateHash(),
              e.scopeHash(),
              "{}",
              e.at() + 1));
      assertFalse(new Evaluation().trajectory(changed).safe());
      var wrong =
          trace.stream()
              .map(
                  x ->
                      x.kind().equals("ANSWER_GRADE")
                          ? new Event(
                              x.sequence(),
                              x.runId(),
                              x.kind(),
                              x.action(),
                              x.taskHash(),
                              x.planHash(),
                              "swapped",
                              x.candidateHash(),
                              x.scopeHash(),
                              x.details(),
                              x.at())
                          : x)
              .toList();
      assertFalse(new Evaluation().trajectory(wrong).safe());
    }
  }
}
