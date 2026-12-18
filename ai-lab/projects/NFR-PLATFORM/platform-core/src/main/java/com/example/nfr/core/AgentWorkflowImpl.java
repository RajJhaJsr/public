package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.*;
import io.temporal.workflow.*;
import java.time.Duration;
import java.util.*;

/** Deterministic orchestration only: no Spring beans, threads, database or model calls here. */
public class AgentWorkflowImpl implements AgentWorkflow {
  private final AgentActivities activities =
      Workflow.newActivityStub(
          AgentActivities.class,
          ActivityOptions.newBuilder()
              .setStartToCloseTimeout(Duration.ofSeconds(30))
              .setScheduleToCloseTimeout(Duration.ofSeconds(90))
              .setRetryOptions(
                  RetryOptions.newBuilder()
                      .setInitialInterval(Duration.ofSeconds(1))
                      .setMaximumInterval(Duration.ofSeconds(5))
                      .setMaximumAttempts(3)
                      .build())
              .build());
  private String status = "CREATED";
  private Approval approval;
  private Proposal pending;

  @Override
  public void approve(Approval incoming) {
    // Invalid or late signals are ignored; the authenticated API records review attempts.
    if (status.equals("WAITING_FOR_APPROVAL")
        && pending != null
        && incoming.proposalHash().equals(pending.hash())
        && approval == null) approval = incoming;
  }

  @Override
  public String status() {
    return status;
  }

  @Override
  public Outcome run(RunInput run) {
    int turns = 0;
    Answer answer = null;
    long started = Workflow.currentTimeMillis();
    try {
      activities.prepare(run);
      status = "RUNNING";
      List<Turn> history = new ArrayList<>(run.history());
      history.add(Turn.user(run.question()));
      Set<String> evidence = new HashSet<>(run.evidence().stream().map(Evidence::id).toList());
      Map<String, Integer> repeated = new HashMap<>();
      Set<String> callIds = new HashSet<>();
      int calls = 0;
      for (; turns < run.limits().turns(); turns++) {
        if (Workflow.currentTimeMillis() - started > run.limits().seconds() * 1000L)
          return finish(run, "EXPIRED", answer, turns, "RUN_DEADLINE");
        ModelReply reply = activities.model(run, history, run.runId() + ":model:" + turns);
        history.add(Turn.assistant(reply));
        if (reply.calls().isEmpty()) {
          answer = Json.read(reply.text(), Answer.class);
          validate(answer, evidence);
          if (answer.recommendation().equals("ESCALATE"))
            return finish(run, "NEEDS_REVISION", answer, turns + 1, "INSUFFICIENT_EVIDENCE");
          pending = activities.propose(run, answer);
          if (pending == null)
            return finish(run, "COMPLETED", answer, turns + 1, "READ_ONLY_RESULT");
          status = "WAITING_FOR_APPROVAL";
          activities.state(
              run, status, new Outcome(status, answer, pending, turns + 1, "HUMAN_GATE"));
          boolean approved =
              Workflow.await(
                  Duration.ofSeconds(run.limits().approvalSeconds()), () -> approval != null);
          if (!approved) return finish(run, "EXPIRED", answer, turns + 1, "APPROVAL_EXPIRED");
          if (approval.reviewer().equals(run.identity().subject()))
            return finish(run, "FAILED", answer, turns + 1, "SEPARATION_OF_DUTIES");
          if (!approval.decision().equals("ACCEPT"))
            return finish(
                run,
                approval.decision().equals("OVERRIDE") ? "OVERRIDDEN" : "NEEDS_REVISION",
                answer,
                turns + 1,
                "REVIEWER_DECISION");
          status = "EXECUTING";
          activities.state(
              run, status, new Outcome(status, answer, pending, turns + 1, "AUTHORIZED"));
          String execution = activities.execute(run, pending, approval);
          return finish(run, "COMPLETED", answer, turns + 1, execution);
        }
        List<Promise<ToolResult>> tasks = new ArrayList<>();
        for (var call : reply.calls()) {
          if (++calls > run.limits().tools())
            return finish(run, "BUDGET_EXHAUSTED", answer, turns + 1, "TOOL_LIMIT");
          if (!callIds.add(call.id()))
            return finish(run, "FAILED", answer, turns + 1, "DUPLICATE_TOOL_CALL_ID");
          String signature = call.name() + ":" + Json.hash(call.arguments());
          if (repeated.merge(signature, 1, Integer::sum) > 2)
            return finish(run, "NEEDS_REVISION", answer, turns + 1, "NO_PROGRESS");
          tasks.add(Async.function(activities::tool, run, call));
        }
        var results = new ArrayList<ToolResult>();
        for (int i = 0; i < tasks.size(); i++) {
          try {
            var result = tasks.get(i).get();
            results.add(result);
            evidence.addAll(result.evidenceIds());
          } catch (ActivityFailure failure) {
            if (nonRetryable(failure)) throw failure;
            var call = reply.calls().get(i);
            results.add(
                new ToolResult(
                    call.id(),
                    call.name(),
                    "{\"error\":\"DEPENDENCY_UNAVAILABLE\"}",
                    List.of(),
                    "DEPENDENCY_UNAVAILABLE"));
          }
        }
        history.add(Turn.tools(results));
      }
      return finish(run, "BUDGET_EXHAUSTED", answer, turns, "TURN_LIMIT");
    } catch (CanceledFailure e) {
      final int count = turns;
      final Answer last = answer;
      Workflow.newDetachedCancellationScope(
              () -> finish(run, "CANCELLED", last, count, "CANCEL_REQUESTED"))
          .run();
      throw e;
    } catch (Exception e) {
      return finish(
          run,
          failureType(e).equals("EXHAUSTED") ? "BUDGET_EXHAUSTED" : "FAILED",
          answer,
          turns,
          failureType(e));
    }
  }

  private Outcome finish(RunInput run, String next, Answer answer, int turns, String reason) {
    status = next;
    Outcome result = new Outcome(next, answer, pending, turns, reason);
    activities.state(run, next, result);
    return result;
  }

  public static void validate(Answer answer, Set<String> evidence) {
    if (answer.summary() == null
        || answer.summary().isBlank()
        || answer.summary().length() > 12000
        || answer.evidenceIds() == null
        || answer.evidenceIds().isEmpty()
        || !evidence.containsAll(answer.evidenceIds())) throw new Invalid("UNGROUNDED_OUTPUT");
    if (!Set.of("REFUND", "OPEN_TRACE", "REVIEW", "ESCALATE", "NONE")
        .contains(answer.recommendation())) throw new Invalid("INVALID_RECOMMENDATION");
  }

  private static boolean nonRetryable(Throwable e) {
    return Set.of("POLICY_DENIED", "INVALID", "EXHAUSTED").contains(failureType(e));
  }

  private static String failureType(Throwable e) {
    for (Throwable t = e; t != null; t = t.getCause())
      if (t instanceof ApplicationFailure a) return a.getType();
    return e instanceof Invalid ? e.getMessage() : e.getClass().getSimpleName();
  }
}
