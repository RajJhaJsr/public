package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

@Component
public class ReviewTools {
  private final KnowledgeStore knowledge;
  private final org.springframework.beans.factory.ObjectProvider<PolicyMcpClient> mcp;

  public ReviewTools(
      KnowledgeStore knowledge,
      org.springframework.beans.factory.ObjectProvider<PolicyMcpClient> mcp) {
    this.knowledge = knowledge;
    this.mcp = mcp;
  }

  @Tool(description = "Read approved contract-review policy for this specialist's scope.")
  public String contractPolicy(ToolContext context) {
    RunInput run = (RunInput) context.getContext().get("run");
    if (mcp.getIfAvailable() != null)
      return mcp.getObject().lookup(run.domain().replace("contract-", ""));
    var chunks = knowledge.search(run.identity(), "review", "v1", "contract policy");
    if (chunks.isEmpty()) throw new Invalid("NO_POLICY_EVIDENCE");
    return Json.write(Map.of("evidenceId", chunks.get(0).id(), "chunks", chunks));
  }
}
