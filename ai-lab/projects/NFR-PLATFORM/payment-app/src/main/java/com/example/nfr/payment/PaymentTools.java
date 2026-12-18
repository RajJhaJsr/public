package com.example.nfr.payment;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

@Component
public class PaymentTools {
  private final PaymentLedger ledger;
  private final KnowledgeStore knowledge;

  public PaymentTools(PaymentLedger ledger, KnowledgeStore knowledge) {
    this.ledger = ledger;
    this.knowledge = knowledge;
  }

  private RunInput run(ToolContext context) {
    return (RunInput) context.getContext().get("run");
  }

  @Tool(
      description =
          "Read the payment bound to this authorized investigation. No other payment can be"
              + " selected.")
  public String paymentDetails(ToolContext context) {
    var run = run(context);
    var p = ledger.get(run.identity().tenant(), run.resourceId());
    return Json.write(Map.of("evidenceId", "payment:" + p.id() + ":" + p.version(), "payment", p));
  }

  @Tool(description = "Read settlement observations for the payment bound to this investigation.")
  public String settlementEvents(ToolContext context) {
    var run = run(context);
    var p = ledger.get(run.identity().tenant(), run.resourceId());
    return Json.write(
        Map.of(
            "evidenceId",
            "events:" + p.id() + ":" + p.version(),
            "status",
            p.status(),
            "source",
            "local-business-simulator"));
  }

  @Tool(
      description =
          "Retrieve approved refund and payment investigation policy. Query must describe the"
              + " policy needed.")
  public String searchPolicy(String query, ToolContext context) {
    var run = run(context);
    var chunks = knowledge.search(run.identity(), "investigate", run.policyVersion(), query);
    if (chunks.isEmpty()) throw new Invalid("NO_POLICY_EVIDENCE");
    return Json.write(Map.of("evidenceId", chunks.get(0).id(), "chunks", chunks));
  }
}
