package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.util.Map;
import org.springframework.stereotype.Component;

/** Application-owned lifecycle hooks; enforcement exceptions intentionally propagate. */
@Component
public class LifecycleHooks {
  private final AuditStore audit;
  private final ObservationRegistry observations;

  public LifecycleHooks(AuditStore audit, ObservationRegistry observations) {
    this.audit = audit;
    this.observations = observations;
  }

  public Observation beforeModel(RunInput run, String step) {
    audit.append(
        run.identity().tenant(),
        run.runId(),
        step + ":before",
        "MODEL_REQUEST",
        Map.of(
            "promptVersion",
            run.promptVersion(),
            "policyVersion",
            run.policyVersion(),
            "subject",
            run.identity().subject(),
            "question",
            run.question(),
            "evidence",
            run.evidence()));
    return Observation.createNotStarted("nfr.model", observations)
        .lowCardinalityKeyValue("domain", run.domain())
        .highCardinalityKeyValue("run.id", run.runId())
        .start();
  }

  public void afterModel(RunInput run, String step, ModelReply result) {
    audit.append(
        run.identity().tenant(),
        run.runId(),
        step + ":after",
        "MODEL_RESPONSE",
        Map.of(
            "response",
            result,
            "traceId",
            io.opentelemetry.api.trace.Span.current().getSpanContext().getTraceId()));
  }

  public void beforeTool(RunInput run, ToolCall call) {
    run.identity().require(run.domain().startsWith("contract") ? "review" : "investigate");
    if (call.arguments() == null || call.arguments().length() > 4096)
      throw new Invalid("TOOL_ARGUMENT_LIMIT");
    audit.append(
        run.identity().tenant(),
        run.runId(),
        call.id() + ":" + run.runId() + ":before",
        "TOOL_PROPOSED",
        Map.of(
            "tool",
            call.name(),
            "arguments",
            call.arguments(),
            "actor",
            run.identity().subject(),
            "resource",
            run.resourceId()));
  }

  public void afterTool(RunInput run, ToolResult result) {
    audit.append(
        run.identity().tenant(),
        run.runId(),
        result.id() + ":" + run.runId() + ":after",
        "TOOL_RESULT",
        result);
  }

  public Observation toolObservation(RunInput run, ToolCall call) {
    return Observation.createNotStarted("nfr.tool", observations)
        .lowCardinalityKeyValue("tool", call.name())
        .highCardinalityKeyValue("run.id", run.runId())
        .start();
  }

  public void onFailure(RunInput run, String step, Throwable error) {
    audit.append(
        run.identity().tenant(),
        run.runId(),
        step + ":failed",
        "FAILURE",
        Map.of("type", error.getClass().getSimpleName(), "code", safeCode(error)));
  }

  private String safeCode(Throwable e) {
    String s = e.getMessage();
    return s != null && s.matches("[A-Z_]{1,80}") ? s : "DEPENDENCY_FAILURE";
  }
}
