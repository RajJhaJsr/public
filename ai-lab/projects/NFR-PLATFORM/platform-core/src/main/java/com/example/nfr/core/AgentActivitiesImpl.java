package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.temporal.activity.Activity;
import io.temporal.failure.ApplicationFailure;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

@Component
public class AgentActivitiesImpl implements AgentActivities {
  private final RunStore runs;
  private final ModelGateway models;
  private final ToolCatalog tools;
  private final LifecycleHooks hooks;
  private final ObjectProvider<BusinessActions> actions;

  public AgentActivitiesImpl(
      RunStore runs,
      ModelGateway models,
      ToolCatalog tools,
      LifecycleHooks hooks,
      ObjectProvider<BusinessActions> actions) {
    this.runs = runs;
    this.models = models;
    this.tools = tools;
    this.hooks = hooks;
    this.actions = actions;
  }

  public void prepare(RunInput run) {
    guard(
        () -> {
          if (run.runId().contains("--unit--")) runs.child(run);
          runs.state(run.runId(), "RUNNING", null, null);
          return null;
        });
  }

  public ModelReply model(RunInput run, List<Turn> history, String step) {
    return guard(
        () ->
            models.call(run, history, step, Activity.getExecutionContext().getInfo().getAttempt()));
  }

  public ToolResult tool(RunInput run, ToolCall call) {
    return guard(
        () -> {
          hooks.beforeTool(run, call);
          var observation = hooks.toolObservation(run, call);
          try (var scope = observation.openScope()) {
            var result = tools.invoke(run, call);
            hooks.afterTool(run, result);
            return result;
          } catch (RuntimeException e) {
            observation.error(e);
            hooks.onFailure(run, call.id() + ":tool", e);
            throw e;
          } finally {
            observation.stop();
          }
        });
  }

  public Proposal propose(RunInput run, Answer answer) {
    return guard(
        () -> {
          var domain = actions.getIfAvailable();
          return domain == null ? null : domain.propose(run, answer);
        });
  }

  public String execute(RunInput run, Proposal proposal, Approval approval) {
    return guard(
        () -> Objects.requireNonNull(actions.getIfAvailable()).execute(run, proposal, approval));
  }

  public void state(RunInput run, String status, Outcome result) {
    guard(
        () -> {
          runs.state(run.runId(), status, result, result == null ? null : result.proposal());
          return null;
        });
  }

  private <T> T guard(Supplier<T> action) {
    try {
      return action.get();
    } catch (Denied e) {
      throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "POLICY_DENIED");
    } catch (Invalid | Conflict e) {
      throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "INVALID");
    } catch (Exhausted e) {
      throw ApplicationFailure.newNonRetryableFailure(e.getMessage(), "EXHAUSTED");
    }
  }
}
