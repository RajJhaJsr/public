package com.example.research;

import com.example.research.core.*;

import java.time.Duration;
import java.util.*;

import static com.example.research.core.Domain.*;
import static com.example.research.core.Ports.*;

/**
 * Each stage is independently runnable with fresh fixture state.
 */
public final class ResearchLab {
    private final SpringAgents spring;

    public ResearchLab(boolean trace) {
        spring = new SpringAgents(trace);
    }

    private static Request req(Scenario s, Topic... topics) {
        return new Request("Investigate fictional bank financial position", Set.of(topics), s);
    }

    private static Request all(Scenario s) {
        return req(s, Topic.values());
    }

    private Coordinator coordinator(int tasks, int rounds) {
        return new Coordinator(spring, spring, Duration.ofSeconds(3), tasks, rounds);
    }

    private Snapshot run(Request r) {
        return coordinator(10, 3).run(r);
    }

    private Result direct(Role role, Topic topic, Scenario scenario) {
        var r = req(scenario, topic);
        var t = new Task("direct", role, topic, "inspect " + topic);
        return spring.run(Registry.get(role), t, Context.forTask(r, t, List.of()), new FixtureGateway(scenario));
    }

    private void show(Object o) {
        System.out.println(o);
    }

    public void stage(int n) {
        System.out.println("\n=== Stage 7." + n + " ===");
        switch (n) {
            case 1 -> {
                for (var r : Role.values()) show(Registry.get(r));
            }
            case 2 -> {
                var r = req(Scenario.NORMAL, Topic.LIQUIDITY);
                show(spring.initial(r));
                show(run(r).results());
            }
            case 3 -> {
                show("Hub routes all results; workers hold no peer references");
                show(run(all(Scenario.NORMAL)).results());
            }
            case 4 -> {
                show(spring.initial(all(Scenario.NORMAL)));
                show("Inspect --trace for multiple delegate_task calls and tool responses; coordinator dispatches admitted tasks.");
            }
            case 5 -> {
                for (var role : Role.values()) show(Registry.get(role).systemPrompt());
                show(direct(Role.ANALYSIS, Topic.REVENUE, Scenario.NORMAL));
            }
            case 6 -> {
                show(Registry.get(Role.ANALYSIS));
                try {
                    Registry.require(Role.ANALYSIS, "search_public");
                } catch (SecurityException e) {
                    show(e.getMessage());
                }
                show(direct(Role.ANALYSIS, Topic.RISK, Scenario.NORMAL));
                var claims = direct(Role.SEARCH, Topic.REVENUE, Scenario.NORMAL).claims();
                show(spring.verify(claims, claims.getFirst().id()));
                for (var choice : SpringAgents.Choice.values()) show(choice + ": " + spring.choice(choice, false));
                try {
                    spring.choice(SpringAgents.Choice.FORCED, true);
                    throw new AssertionError("Missing tool should fail");
                } catch (IllegalStateException expected) {
                    show(expected.getMessage());
                }
            }
            case 7 -> {
                show(spring.initial(req(Scenario.NORMAL, Topic.LIQUIDITY)));
                show(spring.initial(all(Scenario.NORMAL)));
            }
            case 8 -> {
                var r = all(Scenario.NORMAL);
                var s = run(r);
                var task = new Task("isolated", Role.ANALYSIS, Topic.RISK, "inspect risk");
                var ctx = Context.forTask(r, task, Synthesis.claims(s.results()));
                show(ctx);
                show(spring.run(Registry.get(task.role()), task, ctx, new FixtureGateway(r.scenario())));
            }
            case 9 -> {
                var r = all(Scenario.NORMAL);
                var t = new Task("context", Role.ANALYSIS, Topic.REVENUE, "compare revenue");
                var c = Context.forTask(r, t, direct(Role.SEARCH, Topic.REVENUE, Scenario.NORMAL).claims());
                show(Synthesis.compact(c, 8));
                show(spring.run(Registry.get(t.role()), t, c, new FixtureGateway(r.scenario())));
            }
            case 10 -> show(direct(Role.SEARCH, Topic.REVENUE, Scenario.NORMAL));
            case 11 -> {
                var r = all(Scenario.NORMAL);
                var tasks = spring.initial(r);
                var threads = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
                var core = new Coordinator(spring, (d, t, c, g) -> {
                    threads.add(Thread.currentThread().getName());
                    return spring.run(d, t, c, g);
                }, Duration.ofSeconds(5), 10, 3);
                show(core.dispatch(r, tasks, List.of(), new FixtureGateway(r.scenario())));
                show("Worker threads: " + threads);
            }
            case 12 -> {
                var tasks = spring.initial(all(Scenario.NORMAL));
                show(tasks);
                show("Distinct role/topic lanes; overlapping evidence can be reconciled later.");
            }
            case 13 -> {
                var base = coordinator(1, 1).run(all(Scenario.NORMAL));
                var branch = base.fork("alternate-investigation");
                var resumed = coordinator(10, 3).resume(branch);
                show("Parent results=" + base.results().size() + "; child results=" + resumed.results().size() + "; lineage=" + resumed.parent());
                show(Synthesis.report(resumed.request(), resumed.results()).coverage());
            }
            case 14, 15 -> {
                var r = all(Scenario.NORMAL);
                var s = run(r);
                var t = new Task("compact", Role.ANALYSIS, Topic.REVENUE, "compare estimates");
                var c = Context.forTask(r, t, Synthesis.claims(s.results()));
                show(Synthesis.compact(c, n == 14 ? 2 : 8));
                show(spring.synthesisPlan(r, s.results()));
            }
            case 16 -> {
                var t = new Task("recover", Role.ANALYSIS, Topic.RISK, "inspect risk");
                var r = req(Scenario.RECOVERABLE, Topic.RISK);
                var g = new FixtureGateway(r.scenario());
                show(spring.run(Registry.get(t.role()), t, Context.forTask(r, t, List.of()), g));
                show("Attempts: " + g.attempts(t.id()));
            }
            case 17 -> {
                show(direct(Role.SEARCH, Topic.RISK, Scenario.OUTAGE));
                show(direct(Role.ANALYSIS, Topic.RISK, Scenario.DENIED));
                show(direct(Role.ANALYSIS, Topic.RISK, Scenario.EMPTY));
            }
            case 18 -> show(direct(Role.ANALYSIS, Topic.RISK, Scenario.OUTAGE));
            case 19 -> {
                var r = all(Scenario.TIMEOUT);
                show(run(r).results());
            }
            case 20 -> {
                var r = all(Scenario.OUTAGE);
                var first = coordinator(10, 1).run(r);
                show(first.results());
                show(spring.refine(r, first.results()));
            }
            case 21 -> {
                var r = all(Scenario.OUTAGE);
                var s = run(r);
                show(s.results());
                show(Synthesis.report(r, s.results()).coverage());
            }
            case 22 -> {
                var r = all(Scenario.OUTAGE);
                var limited = coordinator(1, 1).run(r);
                show(Synthesis.report(r, limited.results()).coverage());
                show(Synthesis.report(r, run(r).results()).coverage());
            }
            case 23 -> {
                var s = run(all(Scenario.NORMAL));
                for (var c : Synthesis.claims(s.results())) show(c.id() + " -> " + c.sources());
            }
            case 24 -> {
                var r = all(Scenario.NORMAL);
                var s = run(r);
                show(spring.synthesisPlan(r, s.results()));
                show(Synthesis.report(r, s.results()).markdown());
            }
            case 25 -> {
                var r = all(Scenario.NORMAL);
                show(Synthesis.report(r, run(r).results()).contested());
            }
            case 26 -> {
                var r = all(Scenario.NORMAL);
                var report = Synthesis.report(r, run(r).results());
                show(report.established());
                show(report.contested());
            }
            case 27 -> {
                for (var scenario : List.of(Scenario.DENIED, Scenario.EMPTY, Scenario.OUTAGE)) {
                    var r = all(scenario);
                    show(scenario + ": " + Synthesis.report(r, run(r).results()).coverage());
                }
            }
            case 28 -> {
                var r = all(Scenario.OUTAGE);
                var s = run(r);
                show(spring.synthesisPlan(r, s.results()));
                show(Synthesis.report(r, s.results()).markdown());
            }
            default -> throw new IllegalArgumentException("Stage must be 7.1 through 7.28");
        }
    }

    public Report investigate(Scenario scenario) {
        var r = all(scenario);
        var s = run(r);
        spring.synthesisPlan(r, s.results());
        return Synthesis.report(r, s.results());
    }
}
