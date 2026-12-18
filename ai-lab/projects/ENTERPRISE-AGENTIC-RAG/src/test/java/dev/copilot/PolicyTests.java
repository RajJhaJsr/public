package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class PolicyTests {
  @Test
  void templateCoversAllUseCases() {
    var p = new Policy();
    for (TaskType type : TaskType.values()) {
      Task t =
          new Task(
              type,
              "Explain ACH-INTAKE controls",
              "ACH-INTAKE",
              type == TaskType.VERSION_COMPARISON ? "runbook" : null,
              type == TaskType.VERSION_COMPARISON ? List.of("v3", "v4") : List.of());
      p.task(t);
      p.validate(t, p.plan(t));
    }
  }

  @Test
  void requirementsCannotBeDeleted() {
    var p = new Policy();
    var t = TestRig.qa();
    var plan = p.plan(t);
    assertThrows(
        Failure.class,
        () -> p.validate(t, new Plan(plan.taskHash(), List.of(), plan.actions(), 0)));
  }

  @Test
  void unknownToolCannotAcquireAuthority() {
    var p = new Policy();
    var t = TestRig.qa();
    var plan = p.plan(t);
    assertThrows(
        Failure.class,
        () ->
            p.validate(
                t,
                new Plan(
                    plan.taskHash(),
                    plan.requirements(),
                    List.of(
                        new Action(
                            "A1",
                            "executeSQL",
                            plan.actions().getFirst().query(),
                            plan.actions().getFirst().requirementIds(),
                            List.of())),
                    0)));
  }

  @Test
  void cyclesAndForwardDependenciesRejected() {
    var p = new Policy();
    var t = TestRig.qa();
    var plan = p.plan(t);
    var a = plan.actions().getFirst();
    assertThrows(
        Failure.class,
        () ->
            p.validate(
                t,
                new Plan(
                    plan.taskHash(),
                    plan.requirements(),
                    List.of(
                        new Action("A1", a.tool(), a.query(), a.requirementIds(), List.of("A1"))),
                    0)));
  }

  @Test
  void exactCodesDatesVersionsSurviveRewrite() {
    var p = new Policy();
    var t =
        new Task(
            TaskType.VERSION_COMPARISON,
            "Explain PAY-00127 on 2026-10-01",
            "ACH-INTAKE",
            "runbook",
            List.of("v3", "v4"));
    assertThrows(Failure.class, () -> p.query(t, "ACH-INTAKE PAY-127 v3 v4 2026-10-01"));
    assertThrows(Failure.class, () -> p.query(t, "ACH-INTAKE PAY-00127 v3 v4"));
    assertThrows(Failure.class, () -> p.query(t, "ACH-INTAKE PAY-00127 2026-10-01 v4"));
    p.query(t, "ACH-INTAKE PAY-00127 v3 v4 2026-10-01 controls");
  }

  @Test
  void reviewReserveIsWithinRootBudget() {
    var p = new Policy();
    var used = new EnumMap<Resource, Integer>(Resource.class);
    p.reserve(used, Resource.CHAT_ATTEMPTS, 14, false);
    assertThrows(Failure.class, () -> p.reserve(used, Resource.CHAT_ATTEMPTS, 1, false));
    p.reserve(used, Resource.CHAT_ATTEMPTS, 2, true);
    assertThrows(Failure.class, () -> p.reserve(used, Resource.CHAT_ATTEMPTS, 1, true));
  }

  @Test
  void tokenReserveProtected() {
    var p = new Policy();
    var used = new EnumMap<Resource, Integer>(Resource.class);
    p.reserve(used, Resource.CHAT_TOKENS, 104000, false);
    assertThrows(Failure.class, () -> p.reserve(used, Resource.CHAT_TOKENS, 1, false));
    p.reserve(used, Resource.CHAT_TOKENS, 16000, true);
  }

  @Test
  void duplicateJsonKeysAndTrailingDataFail() {
    assertThrows(Failure.class, () -> Json.read("{\"x\":1,\"x\":2}", Map.class));
    assertThrows(Failure.class, () -> Json.read("{}{}", Map.class));
  }

  @Test
  void nonfiniteZeroAndWrongDimensionEmbeddingsFail() {
    assertThrows(Failure.class, () -> Retrieval.vector(new float[] {Float.NaN}, 1));
    assertThrows(Failure.class, () -> Retrieval.vector(new float[] {0}, 1));
    assertThrows(Failure.class, () -> Retrieval.vector(new float[] {1}, 2));
  }

  @Test
  void localEndpointsOnly() {
    assertThrows(Failure.class, () -> LiveModels.local("https://external.example.com/v1"));
    LiveModels.local("http://model-runner.docker.internal:12434/engines/v1");
  }
}
