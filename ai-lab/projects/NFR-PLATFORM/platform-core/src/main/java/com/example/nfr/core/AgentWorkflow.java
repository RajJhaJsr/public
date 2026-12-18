package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.temporal.workflow.*;

@WorkflowInterface
public interface AgentWorkflow {
  @WorkflowMethod(name = "AgentRun")
  Outcome run(RunInput input);

  @SignalMethod(name = "approve")
  void approve(Approval approval);

  @QueryMethod
  String status();
}
