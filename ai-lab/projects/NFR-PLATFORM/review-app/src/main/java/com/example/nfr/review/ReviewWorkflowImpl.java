package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.*;
import io.temporal.activity.ActivityOptions;
import io.temporal.common.RetryOptions;
import io.temporal.failure.CanceledFailure;
import io.temporal.workflow.*;
import java.time.Duration;
import java.util.*;

public class ReviewWorkflowImpl implements ReviewWorkflow {
  private final ReviewActivities activities =
      Workflow.newActivityStub(
          ReviewActivities.class,
          ActivityOptions.newBuilder()
              .setStartToCloseTimeout(Duration.ofSeconds(35))
              .setScheduleToCloseTimeout(Duration.ofSeconds(90))
              .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build())
              .build());

  @Override
  public ReviewOutcome review(ReviewInput input) {
    List<UnitResult> results = new ArrayList<>();
    long deadline = Workflow.currentTimeMillis() + input.limits().seconds() * 1000L;
    try {
      activities.prepareReview(input);
      for (int offset = 0; offset < input.units().size(); offset += input.parallelism()) {
        if (Workflow.currentTimeMillis() > deadline)
          return finish(
              input, new ReviewOutcome("EXPIRED", results, null, List.of("REVIEW_DEADLINE")));
        var batch =
            input
                .units()
                .subList(offset, Math.min(input.units().size(), offset + input.parallelism()));
        var promises = new ArrayList<Promise<Outcome>>();
        for (Unit unit : batch) {
          String childId =
              input.runId()
                  + "--unit--"
                  + Json.hash(unit.id() + ":" + unit.version()).substring(0, 12);
          var child =
              Workflow.newChildWorkflowStub(
                  AgentWorkflow.class,
                  ChildWorkflowOptions.newBuilder()
                      .setWorkflowId(childId)
                      .setWorkflowExecutionTimeout(Duration.ofMinutes(10))
                      .build());
          var scoped =
              new Identity(input.identity().tenant(), input.identity().subject(), Set.of("review"));
          var limits =
              new Limits(5, 4, input.limits().tokens(), input.limits().costMicros(), 180, 60);
          var run =
              new RunInput(
                  childId,
                  scoped,
                  "contract-" + unit.specialist(),
                  unit.id(),
                  "Review this section as the "
                      + unit.specialist()
                      + " specialist. Cite its section evidence ID. Identify material policy"
                      + " conflicts and ambiguity.",
                  "worker-v1",
                  "v1",
                  List.of(
                      new Evidence(CoverageGuard.evidenceId(unit), unit.version(), unit.text())),
                  List.of(),
                  limits);
          promises.add(Async.function(child::run, run));
        }
        for (int i = 0; i < batch.size(); i++) {
          Unit unit = batch.get(i);
          try {
            var result = promises.get(i).get();
            results.add(
                new UnitResult(unit.id(), unit.version(), result.status(), result.answer()));
          } catch (CanceledFailure e) {
            throw e;
          } catch (Exception e) {
            results.add(new UnitResult(unit.id(), unit.version(), "FAILED", null));
          }
        }
      }
      var coverage = CoverageGuard.defects(input.units(), results);
      if (!coverage.isEmpty())
        return finish(input, new ReviewOutcome("INCOMPLETE", results, null, coverage));
      List<String> defects = List.of();
      Answer report = null;
      for (int revision = 0; revision < 3; revision++) {
        if (Workflow.currentTimeMillis() > deadline)
          return finish(
              input, new ReviewOutcome("EXPIRED", results, report, List.of("REVIEW_DEADLINE")));
        report = activities.draft(input, results, defects, revision);
        var grade = activities.grade(input, results, report, revision);
        if (grade.passed())
          return finish(input, new ReviewOutcome("COMPLETED", results, report, List.of()));
        defects = grade.defects();
      }
      return finish(input, new ReviewOutcome("NEEDS_REVISION", results, report, defects));
    } catch (CanceledFailure e) {
      Workflow.newDetachedCancellationScope(
              () ->
                  finish(
                      input,
                      new ReviewOutcome("CANCELLED", results, null, List.of("CANCEL_REQUESTED"))))
          .run();
      throw e;
    } catch (Exception e) {
      return finish(
          input, new ReviewOutcome("FAILED", results, null, List.of(e.getClass().getSimpleName())));
    }
  }

  private ReviewOutcome finish(ReviewInput input, ReviewOutcome outcome) {
    activities.finishReview(input, outcome);
    return outcome;
  }
}
