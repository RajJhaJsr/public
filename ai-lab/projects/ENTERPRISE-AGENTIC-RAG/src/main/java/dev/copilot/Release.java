package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;

public final class Release {
  private final Runs runs;
  private final Knowledge knowledge;
  private final boolean calibrated;

  public Release(Runs runs, Knowledge knowledge, boolean calibrated) {
    this.runs = runs;
    this.knowledge = knowledge;
    this.calibrated = calibrated;
  }

  public boolean reviewRequired(RunData d) {
    return d.task.type() == TaskType.OPERATIONAL_BRIEF
        || !calibrated && !d.verificationMode.equals("FIXTURE_NOT_LIVE_LLM");
  }

  public void publish(Runs.Lease lease) {
    runs.db.tx(
        () -> {
          Runs.Run run = runs.valid(lease);
          RunData d = lease.data();
          require(run.state() == State.RELEASE_PENDING, "RELEASE_STATE");
          runs.access.lockCurrent(d.scope);
          knowledge.verify(d.scope, d.bundle);
          new Checks().bundle(d.bundle, d.scope);
          new Policy().validate(d.task, d.plan);
          require(
              new Checks().draft(d.task, d.plan, d.bundle, d.candidate.draft()).pass(),
              "CODE_GATE");
          require(
              d.evidenceGrade.verdict() == EvidenceVerdict.SUFFICIENT
                  && d.answerGrade.verdict() == Verdict.PASS,
              "SEMANTIC_GATE");
          new Checks().evidence(d.evidenceGrade, d.plan, d.bundle);
          new Checks().answer(d.answerGrade, d.plan, d.bundle, d.candidate);
          for (Assessment a : List.of(d.evidenceAssessment, d.codeAssessment, d.answerAssessment)) {
            require(
                a.status() == AssessmentStatus.COMPLETE
                    && a.taskHash().equals(Json.hash(d.task))
                    && a.planHash().equals(Json.hash(d.plan))
                    && a.bundleHash().equals(d.bundle.hash())
                    && a.scopeHash().equals(Json.hash(d.scope))
                    && a.policy().equals(Policy.VERSION)
                    && a.resultHash().equals(Json.hash(a.result())),
                "ASSESSMENT_BINDING");
            if (!a.kind().equals("EVIDENCE"))
              require(d.candidate.hash().equals(a.candidateHash()), "CANDIDATE_ASSESSMENT_BINDING");
          }
          require(
              d.candidate.bundleHash().equals(d.bundle.hash())
                  && d.candidate.taskHash().equals(Json.hash(d.task))
                  && d.candidate.hash().equals(Json.hash(d.candidate.draft())),
              "CANDIDATE_BINDING");
          String
              set =
                  Checks.assessmentSet(d.evidenceAssessment, d.codeAssessment, d.answerAssessment),
              binding = Checks.binding(d.candidate, d.bundle, set);
          if (reviewRequired(d) || d.candidate.origin() == Origin.HUMAN)
            require(binding.equals(d.approvedBinding), "APPROVAL_REQUIRED");
          runs.event(
              run.id(),
              d,
              "RELEASE_CHECK",
              "FINAL_CURRENT_AUTHORIZATION",
              Map.of("binding", binding));
          Answer answer = answer(run.id(), d, set);
          runs.db.jdbc.update(
              "INSERT INTO release_record VALUES (?,?,?,?)",
              run.id(),
              Json.write(answer),
              binding,
              runs.clock.millis());
          String eventId = UUID.randomUUID().toString();
          runs.db.jdbc.update(
              "INSERT INTO outbox(id,run_id,event_type,payload,created_at) VALUES"
                  + " (?,?,'ANSWER_RELEASED',?,?)",
              eventId,
              run.id(),
              Json.write(
                  Map.of("eventId", eventId, "runId", run.id(), "answerHash", Json.hash(answer))),
              runs.clock.millis());
          State terminal =
              answer.status() == AnswerStatus.PARTIAL ? State.PARTIAL : State.COMPLETED;
          runs.db.jdbc.update(
              "UPDATE workflow_run SET"
                  + " state=?,revision=revision+1,lease_owner=NULL,lease_until=0,updated_at=?,data=?"
                  + " WHERE id=?",
              terminal.name(),
              runs.clock.millis(),
              Json.write(d),
              run.id());
          runs.event(
              run.id(),
              d,
              "RELEASE",
              "ANSWER_RELEASED",
              Map.of(
                  "binding",
                  binding,
                  "answerHash",
                  Json.hash(answer),
                  "reviewRequired",
                  reviewRequired(d) || d.candidate.origin() == Origin.HUMAN));
          return null;
        });
  }

  private Answer answer(String id, RunData d, String set) {
    var cites = new ArrayList<Citation>();
    Set<String> used = new HashSet<>();
    d.candidate.draft().claims().forEach(c -> used.addAll(c.evidenceIds()));
    for (Evidence e : d.bundle.evidence())
      if (used.contains(e.id()))
        cites.add(
            new Citation(
                id + ":" + e.id(),
                e.id(),
                e.documentId(),
                e.versionId(),
                e.version(),
                e.title(),
                e.section(),
                e.text(),
                e.textHash(),
                e.locators()));
    StringBuilder text = new StringBuilder();
    for (Claim c : d.candidate.draft().claims())
      text.append(c.section())
          .append(": ")
          .append(c.text())
          .append(" [")
          .append(String.join(", ", c.evidenceIds()))
          .append("]\n");
    for (Limitation l : d.candidate.draft().limitations())
      text.append(
              switch (l) {
                case LIVE_STATE_UNAVAILABLE ->
                    "Live operational conditions have not been verified.";
                case INCOMPLETE_EVIDENCE ->
                    "The available evidence does not fully answer the request.";
                case SOURCE_CONFLICT -> "The sources contain an unresolved conflict.";
                case NO_EXECUTION_AUTHORITY ->
                    "This knowledge response does not authorize or execute an operational change.";
              })
          .append('\n');
    return new Answer(
        id,
        d.candidate.draft().status(),
        text.toString(),
        d.candidate.draft().claims(),
        cites,
        d.candidate.draft().limitations(),
        d.candidate.hash(),
        d.bundle.hash(),
        set,
        d.verificationMode);
  }

  public Optional<Answer> read(Actor actor, String id) {
    Runs.Run r = runs.owned(actor, id, false);
    var rows =
        runs.db.jdbc.queryForList(
            "SELECT answer FROM release_record WHERE run_id=?", String.class, id);
    if (rows.isEmpty()) return Optional.empty();
    knowledge.verify(r.data().scope, r.data().bundle);
    return Optional.of(Json.read(rows.getFirst(), Answer.class));
  }
}
