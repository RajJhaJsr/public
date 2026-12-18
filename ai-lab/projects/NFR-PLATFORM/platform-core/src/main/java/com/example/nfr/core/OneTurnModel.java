package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.List;
import org.springframework.ai.tool.ToolCallback;

public interface OneTurnModel {
  ModelReply call(RunInput input, List<Turn> history, List<ToolCallback> tools);
}
