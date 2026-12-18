package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;

/** One bounded durable action per dispatch. Semantic FAIL is never retried unchanged until PASS. */
public final class Workflow {
  private final Runs runs;
  private final Retrieval retrieval;
  private final Knowledge knowledge;
  private final ModelService models;
  private final Reviews reviews;
  private final Release release;
  private final Checks checks = new Checks();
  private final Policy policy = new Policy();

  public Workflow(
      Runs r, Retrieval retrieval, Knowledge k, ModelService m, Reviews reviews, Release release) {
    runs = r;
    this.retrieval = retrieval;
    knowledge = k;
    models = m;
    this.reviews = reviews;
    this.release = release;
  }

  public boolean tick(String id, String worker) {
    var claimed = runs.claim(id, worker);
    if (claimed.isEmpty()) return false;
    Runs.Lease l = claimed.get();
    try {
      step(l);
    } catch (Failure e) {
      handle(l, e);
    } catch (Exception e) {
      handle(l, new Failure("INFRASTRUCTURE_FAILURE", e));
    }
    return true;
  }

  private Map<String, Object> payload(RunData d) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("task", d.task);
    p.put("plan", d.plan);
    p.put("bundle", d.bundle);
    return p;
  }

  private void step(Runs.Lease l) {
    RunData d = l.data();
    runs.check(l);
    State next;
    switch (l.state()) {
      case ACCEPTED -> {
        next = State.PLANNING;
      }
      case PLANNING -> {
        d.plan = policy.plan(d.task);
        if (d.task.type() == TaskType.VERSION_COMPARISON)
          d.plan = models.ask(l, Role.PLANNER, payload(d), Plan.class);
        runs.artifact(l, "PLAN", d.plan);
        next = State.VALIDATING_PLAN;
      }
      case VALIDATING_PLAN -> {
        policy.validate(d.task, d.plan);
        require(d.plan.actions().size() <= 3, "QUERY_VARIANT_LIMIT");
        for (Action a : d.plan.actions())
          require(
              a.tool().equals("searchKnowledge") || a.tool().equals("compareVersions"),
              "TOOL_HANDLE_REQUIRED");
        if (d.queries.isEmpty()) d.queries = d.plan.actions().stream().map(Action::query).toList();
        runs.event(
            l,
            "PLAN_VALIDATED",
            "PLAN_VALIDATED",
            Map.of("requirements", d.plan.requirements().stream().map(Requirement::id).toList()));
        next = State.RETRIEVING;
      }
      case RETRIEVING -> {
        policy.validate(d.task, d.plan);
        runs.reserve(l, Resource.RETRIEVAL_ROUNDS, 1, "retrieval");
        runs.reserve(l, Resource.TOOLS, 1, "searchKnowledge");
        String qh = Json.hash(d.queries);
        require(!d.queryHashes.contains(qh), "NO_NEW_QUERY");
        d.queryHashes.add(qh);
        runs.event(l, "TOOL_ALLOWED", "searchKnowledge", Map.of("queriesHash", qh));
        var result =
            retrieval.search(
                d.scope,
                d.task,
                d.queries,
                new Ports.Meter() {
                  public void reserve(Resource r, int n) {
                    runs.reserve(l, r, n, "retrieval");
                  }

                  public void event(String a, Object details) {
                    runs.event(l, "RETRIEVAL", a, details);
                  }
                });
        Bundle previous = d.bundle;
        d.bundle = result.bundle();
        String support = Json.hash(d.bundle.evidence());
        if (d.bundleHashes.contains(support) && previous != null)
          throw new Failure("NO_NEW_EVIDENCE");
        d.bundleHashes.add(support);
        d.candidate = null;
        d.validation = null;
        d.codeAssessment = null;
        d.answerAssessment = null;
        d.answerGrade = null;
        d.evidenceAssessment = null;
        d.evidenceGrade = null;
        d.approvedBinding = null;
        runs.artifact(l, "RETRIEVAL", result);
        runs.artifact(l, "BUNDLE", d.bundle);
        next = State.VALIDATING_EVIDENCE;
      }
      case VALIDATING_EVIDENCE -> {
        checks.bundle(d.bundle, d.scope);
        knowledge.verify(d.scope, d.bundle);
        runs.event(l, "EVIDENCE_VALIDATED", "PROVENANCE_AND_SCOPE", Map.of());
        next = State.GRADING_EVIDENCE;
      }
      case GRADING_EVIDENCE -> {
        d.evidenceGrade =
            checks.evidence(
                models.ask(l, Role.EVIDENCE_JUDGE, payload(d), EvidenceGrade.class),
                d.plan,
                d.bundle);
        d.evidenceAssessment = models.assessment(l, "EVIDENCE", d.evidenceGrade, null);
        runs.artifact(l, "ASSESSMENT", d.evidenceAssessment);
        runs.event(
            l,
            "EVIDENCE_GRADE",
            d.evidenceGrade.verdict().name(),
            Map.of("assessment", d.evidenceAssessment.id()));
        next =
            switch (d.evidenceGrade.verdict()) {
              case SUFFICIENT -> State.GENERATING;
              case INSUFFICIENT -> State.REWRITING_QUERY;
              case CONFLICT -> State.ABSTAINED;
              case UNKNOWN -> State.AWAITING_INPUT;
            };
      }
      case REWRITING_QUERY -> {
        runs.reserve(l, Resource.PLAN_AMENDMENTS, 1, "query-rewrite");
        var p = payload(d);
        p.put("evidenceGrade", d.evidenceGrade);
        p.put("answerFindings", d.answerGrade == null ? List.of() : d.answerGrade.findings());
        QueryRevision q = models.ask(l, Role.QUERY_REWRITER, p, QueryRevision.class);
        d.queries = policy.rewrite(d.task, q, d.plan);
        d.plan =
            new Plan(
                d.plan.taskHash(), d.plan.requirements(), d.plan.actions(), d.plan.revision() + 1);
        policy.validate(d.task, d.plan);
        d.approvedBinding = null;
        runs.artifact(l, "PLAN", d.plan);
        runs.event(
            l,
            "QUERY_REWRITE",
            "CONSTRAINTS_PRESERVED",
            Map.of("queriesHash", Json.hash(d.queries)));
        next = State.VALIDATING_PLAN;
      }
      case GENERATING, REWRITING_ANSWER -> {
        require(
            d.evidenceGrade != null && d.evidenceGrade.verdict() == EvidenceVerdict.SUFFICIENT,
            "EVIDENCE_GRADE_REQUIRED");
        runs.reserve(l, Resource.MACHINE_CANDIDATES, 1, "draft");
        var p = payload(d);
        if (l.state() == State.REWRITING_ANSWER) {
          p.put("candidate", d.candidate);
          p.put("codeFindings", d.validation);
          p.put("findings", d.answerGrade == null ? List.of() : d.answerGrade.findings());
        }
        Draft draft =
            models.ask(
                l,
                l.state() == State.GENERATING ? Role.GENERATOR : Role.ANSWER_OPTIMIZER,
                p,
                Draft.class);
        String hash = Json.hash(draft);
        require(!d.candidateHashes.contains(hash), "NO_NEW_CANDIDATE");
        d.candidateHashes.add(hash);
        d.candidate =
            new Candidate(
                UUID.randomUUID().toString(),
                hash,
                d.bundle.hash(),
                Json.hash(d.task),
                l.state() == State.GENERATING ? Origin.GENERATOR : Origin.OPTIMIZER,
                draft);
        d.validation = null;
        d.codeAssessment = null;
        d.answerAssessment = null;
        d.answerGrade = null;
        d.approvedBinding = null;
        runs.artifact(l, "CANDIDATE", d.candidate);
        runs.event(
            l, "CANDIDATE", "CANDIDATE_CREATED", Map.of("origin", d.candidate.origin().name()));
        next = State.VALIDATING_ANSWER;
      }
      case VALIDATING_ANSWER -> {
        knowledge.verify(d.scope, d.bundle);
        d.validation = checks.draft(d.task, d.plan, d.bundle, d.candidate.draft());
        d.codeAssessment = models.assessment(l, "CODE", d.validation, d.candidate.hash());
        runs.artifact(l, "ASSESSMENT", d.codeAssessment);
        runs.event(
            l,
            "CODE_GRADE",
            d.validation.pass() ? "PASS" : "FAIL",
            Map.of("codes", d.validation.codes()));
        require(!d.validation.hardFailure(), "HARD_CITATION_OR_POLICY_FAILURE");
        next =
            d.validation.pass()
                ? State.GRADING_ANSWER
                : d.humanPhase ? State.REJECTED : State.REWRITING_ANSWER;
      }
      case GRADING_ANSWER -> {
        var p = payload(d);
        p.put("candidate", d.candidate);
        d.answerGrade =
            checks.answer(
                models.ask(l, Role.ANSWER_JUDGE, p, AnswerGrade.class),
                d.plan,
                d.bundle,
                d.candidate);
        d.answerAssessment = models.assessment(l, "ANSWER", d.answerGrade, d.candidate.hash());
        runs.artifact(l, "ASSESSMENT", d.answerAssessment);
        runs.event(
            l,
            "ANSWER_GRADE",
            d.answerGrade.verdict().name(),
            Map.of("assessment", d.answerAssessment.id()));
        next = State.ROUTING;
      }
      case ROUTING -> {
        next =
            switch (d.answerGrade.verdict()) {
              case PASS -> {
                if (release.reviewRequired(d) || d.candidate.origin() == Origin.HUMAN) {
                  reviews.open(l);
                  yield State.AWAITING_REVIEW;
                }
                yield State.RELEASE_PENDING;
              }
              case REVISE -> d.humanPhase ? State.REJECTED : State.REWRITING_ANSWER;
              case RETRIEVE -> State.REWRITING_QUERY;
              case REVIEW, INSUFFICIENT_EVIDENCE -> State.ABSTAINED;
            };
      }
      case RELEASE_PENDING -> {
        release.publish(l);
        return;
      }
      default -> throw new Failure("UNEXPECTED_WORKFLOW_STATE");
    }
    runs.checkpoint(l, next, next == State.ABSTAINED ? "UNRESOLVED_EVIDENCE_OR_ASSESSMENT" : null);
  }

  private void handle(Runs.Lease l, Failure e) {
    String code = e.code;
    if (code.equals("STALE_LEASE")) return;
    boolean budget = code.startsWith("BUDGET_") || code.startsWith("NO_NEW_");
    boolean temporal = code.contains("DEADLINE") || code.equals("RUN_EXPIRED");
    boolean technical =
        Set.of(
                "MODEL_CAPACITY",
                "EMBEDDING_CAPACITY",
                "DOCLING_UNAVAILABLE",
                "RETRIEVAL_UNAVAILABLE",
                "RETRIEVAL_CAPACITY",
                "LOCAL_UTILITY_UNAVAILABLE",
                "INFRASTRUCTURE_FAILURE",
                "INVALID_JSON",
                "TRUNCATED_MODEL_OUTPUT",
                "CRITERIA_INCOMPLETE",
                "CLAIMS_INCOMPLETE",
                "REQUIREMENTS_INCOMPLETE",
                "INCONSISTENT_JUDGE_PASS",
                "INCONSISTENT_EVIDENCE_PASS")
            .contains(code);
    try {
      if (l.state() == State.GRADING_ANSWER || l.state() == State.GRADING_EVIDENCE) {
        RunData d = l.data();
        String kind = l.state() == State.GRADING_ANSWER ? "ANSWER" : "EVIDENCE";
        var a =
            models.assessment(
                l, kind, Map.of("error", code), d.candidate == null ? null : d.candidate.hash());
        var failed =
            new Assessment(
                a.id(),
                a.kind(),
                code.contains("UNAVAILABLE")
                        || code.contains("INFRASTRUCTURE")
                        || code.contains("CAPACITY")
                    ? AssessmentStatus.UNAVAILABLE
                    : AssessmentStatus.INVALID,
                a.taskHash(),
                a.planHash(),
                a.bundleHash(),
                a.candidateHash(),
                a.scopeHash(),
                a.policy(),
                a.model(),
                a.promptHash(),
                a.attempt(),
                a.resultHash(),
                a.result());
        runs.artifact(l, "ASSESSMENT", failed);
      }
      runs.event(l, "ACTION_ERROR", code, Map.of());
      if (technical && l.data().technicalFailures.merge(l.state().name(), 1, Integer::sum) <= 1) {
        runs.checkpoint(l, l.state(), code);
        return;
      }
    } catch (Failure ignored) {
    }
    runs.fail(l, temporal ? State.EXPIRED : budget ? State.ABSTAINED : State.FAILED, code);
  }
}
