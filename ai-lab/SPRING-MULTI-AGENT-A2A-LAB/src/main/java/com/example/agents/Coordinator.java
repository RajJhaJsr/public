package com.example.agents;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static com.example.agents.Contracts.*;

/** Start here after Contracts. This class owns orchestration; A2A does not schedule agents for us. */
@Service
public class Coordinator {
    static class Run {
        final String id = UUID.randomUUID().toString();
        final StartRequest request;
        final OrderSnapshot order;
        final long deadline;
        final String mode;
        volatile boolean canceled;
        RunState state = RunState.RUNNING;
        Plan plan;
        Decision decision;
        final List<AgentResult> results = new ArrayList<>();
        final List<TraceEvent> events = new ArrayList<>();
        Run(StartRequest request, OrderSnapshot order, long budget, String mode) {
            this.request = request; this.order = order; this.deadline = System.currentTimeMillis()+budget; this.mode=mode;
        }
        synchronized void trace(String event, Skill skill, String detail) {
            events.add(new TraceEvent(events.size()+1, Instant.now().toString(), event, skill, detail));
        }
        synchronized RunView view() { return new RunView(id, request.orderId(), state, mode, plan, List.copyOf(results), decision, List.copyOf(events)); }
        synchronized void setPlan(Plan value) { plan = value; }
        synchronized void add(AgentResult value) {
            results.add(value); trace("RESULT", value.skill(), value.outcome().name());
        }
        synchronized void finish(Decision value) {
            if (canceled || state != RunState.RUNNING) return;
            decision = value; state = value.state();
            trace("COMPLETENESS_CHECKED", null, "Missing required checks: " + value.missingSkills().size());
            trace("FINISHED", null, state.name());
        }
        synchronized void cancel() {
            if (state != RunState.RUNNING) return;
            canceled = true; state = RunState.CANCELED;
            decision = new Decision(RunState.CANCELED, required(request.objective()), List.of(), "INVESTIGATION_CANCELED", true);
            trace("CANCEL_REQUESTED", null, "Stop active delegations; remote cancellation is best effort");
        }
    }
    private record Submitted(String fingerprint, Run run) {}
    private final Map<String,Run> runs = new LinkedHashMap<>();
    private final Map<String,Submitted> submissions = new HashMap<>();
    private final Reasoner reasoner;
    private final Delegator delegator;
    private final LabProperties settings;
    private final ExecutorService orchestration, delegation;
    public Coordinator(Reasoner reasoner, Delegator delegator, LabProperties settings,
            @Qualifier("orchestrationPool") ExecutorService orchestration,
            @Qualifier("delegationPool") ExecutorService delegation) {
        this.reasoner=reasoner; this.delegator=delegator; this.settings=settings;
        this.orchestration=orchestration; this.delegation=delegation;
    }
    public synchronized RunView start(String requestId, StartRequest request) {
        if (requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,100}")) throw new IllegalArgumentException("Invalid X-Request-Id");
        String fingerprint = Json.write(request);
        Submitted prior = submissions.get(requestId);
        if (prior != null) {
            if (!prior.fingerprint().equals(fingerprint)) throw new Conflict("X-Request-Id reused with different content");
            return prior.run().view();
        }
        if (runs.size() >= settings.maxStoredTasks()) throw new Capacity("Lab run storage is full; restart the local lab");
        var order = Fixtures.order(request.orderId());
        var run = new Run(request, order, settings.runTimeoutMs(), reasoner.mode());
        run.trace("ACCEPTED", null, "Read-only investigation accepted");
        runs.put(run.id, run); submissions.put(requestId, new Submitted(fingerprint, run));
        try { orchestration.submit(() -> execute(run)); }
        catch (RejectedExecutionException e) {
            runs.remove(run.id); submissions.remove(requestId);
            throw new Capacity("Coordinator is busy");
        }
        return run.view();
    }
    private void execute(Run run) {
        try {
            if (run.canceled) return;
            run.trace("PLAN", null, "Build the required specialist plan");
            Plan plan;
            try {
                plan = reasoner.plan(run.request.objective(), run.request.question());
                validatePlan(run.request.objective(), plan);
            } catch (Exception e) {
                // Model mistakes cannot remove required checks or create arbitrary remote agents.
                plan = new Reasoner.Demo().plan(run.request.objective(), "");
                run.trace("PLAN_FALLBACK", null, "Use deterministic required-check plan");
            }
            run.setPlan(plan);
            run.trace("PLAN_VALIDATED", null, "Allowed specialists and required coverage checked");
            if (run.canceled) return;
            var completion = new ExecutorCompletionService<AgentResult>(delegation);
            Map<Future<AgentResult>,Skill> pending = new HashMap<>();
            for (Skill skill : plan.delegates()) {
                WorkOrder work = ContextProjector.project(run.order, skill, run.id, run.deadline);
                run.trace("CONTEXT_PROJECTED", skill, String.join(",", work.facts().keySet()));
                if (System.currentTimeMillis() >= run.deadline) {
                    run.add(AgentResult.error(skill, Outcome.TIMEOUT, "No remaining run budget")); continue;
                }
                try {
                    Future<AgentResult> future = completion.submit(() -> {
                        try {
                            run.trace("DELEGATE", skill, "Start independent task");
                            return delegator.investigate(work, () -> run.canceled,
                                    (event, detail) -> run.trace(event, skill, detail));
                        } catch (Exception e) { return AgentResult.error(skill, Outcome.FAILED, "Unexpected delegation failure"); }
                    });
                    pending.put(future, skill);
                } catch (RejectedExecutionException e) {
                    run.add(AgentResult.error(skill, Outcome.UNAVAILABLE, "Delegation capacity exhausted"));
                }
            }
            // Fan-out happened ABOVE the wait. Each result is retained independently.
            // Gateway enforces the shared deadline and a 250 ms cleanup budget per branch.
            // This outer guard also protects the coordinator if an adapter violates its contract.
            while (!pending.isEmpty()) {
                long remaining = run.deadline + 500 - System.currentTimeMillis();
                if (remaining <= 0) {
                    pending.forEach((future, skill) -> {
                        future.cancel(true); // Interrupt is a request; it does not guarantee remote stop.
                        run.add(AgentResult.error(skill, Outcome.TIMEOUT, "Coordinator join deadline expired"));
                    });
                    break;
                }
                Future<AgentResult> finished = completion.poll(Math.min(100, remaining), TimeUnit.MILLISECONDS);
                if (finished != null) { pending.remove(finished); run.add(finished.get()); }
            }
            if (run.canceled) return;
            run.trace("RECONCILE", null, "Compare shared facts and source versions");
            run.finish(Reconciler.reconcile(run.request.objective(), run.view().results()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); run.cancel();
        } catch (Exception e) {
            run.finish(new Decision(RunState.FAILED, required(run.request.objective()), List.of(), "COORDINATOR_FAILED", true));
        }
    }
    static void validatePlan(Objective objective, Plan plan) {
        var required = new HashSet<>(required(objective));
        if (plan == null || plan.delegates().size() != required.size()
                || !new HashSet<>(plan.delegates()).equals(required) || plan.reason() == null || plan.reason().length() > 1000)
            throw new IllegalArgumentException("Incomplete, duplicate or unauthorized plan");
    }
    public synchronized RunView get(String id) {
        Run run = runs.get(id);
        if (run == null) throw new NotFound("Investigation not found");
        return run.view();
    }
    public synchronized RunView cancel(String id) {
        Run run = runs.get(id);
        if (run == null) throw new NotFound("Investigation not found");
        run.cancel(); return run.view();
    }
    static class Conflict extends RuntimeException { Conflict(String m) { super(m); } }
    static class Capacity extends RuntimeException { Capacity(String m) { super(m); } }
    static class NotFound extends RuntimeException { NotFound(String m) { super(m); } }
}
