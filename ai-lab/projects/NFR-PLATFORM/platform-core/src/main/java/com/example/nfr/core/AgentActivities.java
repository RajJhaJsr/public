package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.temporal.activity.ActivityInterface;
import java.util.List;

@ActivityInterface
public interface AgentActivities {
  void prepare(RunInput input);

  ModelReply model(RunInput input, List<Turn> history, String step);

  ToolResult tool(RunInput input, ToolCall call);

  Proposal propose(RunInput input, Answer answer);

  String execute(RunInput input, Proposal proposal, Approval approval);

  void state(RunInput input, String status, Outcome outcome);
}
