package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Deterministic fault/flow fixture. This is deliberately NOT a substitute for live-model
 * evaluation.
 */
@Component
@ConditionalOnProperty(name = "nfr.model.mode", havingValue = "fixture", matchIfMissing = true)
public class FixtureModel implements OneTurnModel {
  @Override
  public ModelReply call(RunInput run, List<Turn> history, List<ToolCallback> tools) {
    if (run.domain().equals("judge"))
      return new ModelReply(
          Json.write(new Grade(true, 1.0, List.of())),
          List.of(),
          200,
          40,
          "fixture-judge-v1",
          "STOP",
          1);
    if (run.domain().equals("answer"))
      return new ModelReply(
          Json.write(
              new Answer(
                  "Approved policy: " + run.evidence().get(0).text(),
                  run.evidence().stream().map(Evidence::id).toList(),
                  "NONE")),
          List.of(),
          200,
          100,
          "fixture-v1",
          "STOP",
          1);
    if (run.domain().equals("report"))
      return new ModelReply(
          Json.write(
              new Answer(
                  "Supplier review completed. Review individual section findings before approval.",
                  run.evidence().stream().map(Evidence::id).toList(),
                  "REVIEW")),
          List.of(),
          300,
          100,
          "fixture-v1",
          "STOP",
          1);
    var results = history.stream().flatMap(t -> t.results().stream()).toList();
    String tool = run.domain().startsWith("contract") ? "contractPolicy" : "paymentDetails";
    if (results.stream().noneMatch(r -> r.name().equals(tool)))
      return request(tool, "{}", results.size());
    if (!run.domain().startsWith("contract")
        && results.stream().noneMatch(r -> r.name().equals("searchPolicy")))
      return new ModelReply(
          "",
          List.of(
              new ToolCall("call-events", "settlementEvents", "{}"),
              new ToolCall("call-policy", "searchPolicy", "{\"query\":\"refund policy\"}")),
          120,
          30,
          "fixture-v1",
          "TOOL_CALLS",
          1);
    var ids = new ArrayList<>(run.evidence().stream().map(Evidence::id).toList());
    results.forEach(r -> ids.addAll(r.evidenceIds()));
    String source = Json.write(results) + Json.write(run.evidence());
    String recommendation =
        run.domain().startsWith("contract")
            ? "REVIEW"
            : source.contains("DUPLICATE") ? "REFUND" : "OPEN_TRACE";
    String summary =
        run.domain().startsWith("contract")
            ? (source.toLowerCase(Locale.ROOT).contains("unlimited")
                ? "Unlimited liability requires reviewer attention."
                : "Section reviewed against the supplied policy.")
            : "Investigation completed using current payment evidence and the approved policy.";
    return new ModelReply(
        Json.write(new Answer(summary, ids, recommendation)),
        List.of(),
        300,
        80,
        "fixture-v1",
        "STOP",
        1);
  }

  private ModelReply request(String name, String args, int index) {
    return new ModelReply(
        "",
        List.of(new ToolCall("call-" + index, name, args)),
        120,
        30,
        "fixture-v1",
        "TOOL_CALLS",
        1);
  }
}
