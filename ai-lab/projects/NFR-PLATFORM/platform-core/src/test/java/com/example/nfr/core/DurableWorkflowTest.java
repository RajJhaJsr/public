package com.example.nfr.core;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import io.temporal.client.*;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;

class DurableWorkflowTest {
  TestWorkflowEnvironment env;
  FakeActivities activities;

  @BeforeEach
  void setup() {
    env = TestWorkflowEnvironment.newInstance();
    var worker = env.newWorker("test");
    worker.registerWorkflowImplementationTypes(AgentWorkflowImpl.class);
    activities = new FakeActivities();
    worker.registerActivitiesImplementations(activities);
    env.start();
  }

  @AfterEach
  void close() {
    env.close();
  }

  AgentWorkflow stub(String id) {
    return env.getWorkflowClient()
        .newWorkflowStub(
            AgentWorkflow.class,
            WorkflowOptions.newBuilder().setWorkflowId(id).setTaskQueue("test").build());
  }

  RunInput input(String id) {
    return new RunInput(
        id,
        new Identity("acme", "analyst", Set.of("investigate")),
        "payment",
        "P123",
        "Investigate",
        "v1",
        "v1",
        List.of(),
        List.of(),
        new Limits(5, 5, 20000, 100000, 120, 10));
  }

  @Test
  void activityRetriesAndWorkflowReplaysWithoutRepeatingExternalCalls() throws Exception {
    activities.failFirst = true;
    var result = stub("replay").run(input("replay"));
    assertEquals("COMPLETED", result.status());
    assertEquals(3, activities.modelCalls.get());
    int before = activities.modelCalls.get();
    WorkflowExecutionHistory history = env.getWorkflowClient().fetchHistory("replay");
    WorkflowReplayer.replayWorkflowExecution(history, AgentWorkflowImpl.class);
    assertEquals(before, activities.modelCalls.get());
  }

  @Test
  void approvalSurvivesDurableWaitAndExecutesOnce() {
    activities.proposal = true;
    var workflow = stub("approve");
    env.registerDelayedCallback(
        Duration.ofSeconds(2),
        () -> workflow.approve(new Approval("ACCEPT", "hash", "reviewer", "checked")));
    var result = workflow.run(input("approve"));
    assertEquals("COMPLETED", result.status());
    assertEquals(1, activities.executions.get());
  }

  @Test
  void approvalExpiryDoesNotExecuteAction() {
    activities.proposal = true;
    var result = stub("expiry").run(input("expiry"));
    assertEquals("EXPIRED", result.status());
    assertEquals(0, activities.executions.get());
  }

  @Test
  void fabricatedEvidenceFailsClosed() {
    activities.badEvidence = true;
    assertEquals("FAILED", stub("bad").run(input("bad")).status());
    assertEquals(0, activities.executions.get());
  }

  public static class FakeActivities implements AgentActivities {
    AtomicInteger modelCalls = new AtomicInteger(), executions = new AtomicInteger();
    boolean failFirst, proposal, badEvidence;

    public void prepare(RunInput r) {}

    public ModelReply model(RunInput r, List<Turn> h, String step) {
      int n = modelCalls.incrementAndGet();
      if (failFirst && n == 1) throw new RuntimeException("temporary");
      if (h.stream().noneMatch(t -> !t.results().isEmpty()))
        return new ModelReply(
            "", List.of(new ToolCall("c1", "paymentDetails", "{}")), 10, 10, "fixture", "TOOLS", 1);
      return new ModelReply(
          Json.write(new Answer("Checked", List.of(badEvidence ? "fake" : "source"), "REFUND")),
          List.of(),
          10,
          10,
          "fixture",
          "STOP",
          1);
    }

    public ToolResult tool(RunInput r, ToolCall c) {
      return new ToolResult(c.id(), c.name(), "{}", List.of("source"), null);
    }

    public Proposal propose(RunInput r, Answer a) {
      return proposal ? new Proposal("REFUND", "P123", 1, 100, "USD", "hash") : null;
    }

    public String execute(RunInput r, Proposal p, Approval a) {
      executions.incrementAndGet();
      return "DONE";
    }

    public void state(RunInput r, String s, Outcome o) {}
  }
}
