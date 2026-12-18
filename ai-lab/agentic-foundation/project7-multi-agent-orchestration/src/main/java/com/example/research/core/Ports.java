package com.example.research.core;

import java.util.*;

import static com.example.research.core.Domain.*;

public final class Ports {
    private Ports() {
    }

    public interface Planner {
        List<Task> initial(Request request);

        List<Task> refine(Request request, List<Result> previous);
    }

    public interface Worker {
        Result run(Definition definition, Task task, Context context, FixtureGateway gateway);
    }

    /**
     * A fresh fixture model per invocation is represented by a stateless call.
     */
    public static Worker scriptedWorker() {
        return (d, t, c, g) -> g.fetch(t, Registry.tool(d.role()), c.scope());
    }

    public static final class ScriptedPlanner implements Planner {
        public List<Task> initial(Request r) {
            var tasks = new ArrayList<Task>();
            for (Topic topic : r.topics().stream().sorted().toList()) {
                if (topic == Topic.REVENUE) {
                    tasks.add(task(Role.SEARCH, topic, "reported revenue and prior period"));
                    tasks.add(task(Role.ANALYSIS, topic, "independent estimate and methodology"));
                } else
                    tasks.add(task(topic == Topic.RISK ? Role.ANALYSIS : Role.SEARCH, topic, "primary evidence for " + topic));
            }
            return List.copyOf(tasks);
        }

        public List<Task> refine(Request r, List<Result> previous) {
            var out = new ArrayList<Task>();
            // Complete missing initial lanes (not just topics); a single source does not finish a two-source plan.
            for (Task candidate : initial(r))
                if (previous.stream().noneMatch(x -> x.task().topic() == candidate.topic() && x.task().role() == candidate.role()))
                    out.add(candidate);
            for (Topic topic : r.topics().stream().sorted().toList()) {
                var matching = previous.stream().filter(x -> x.task().topic() == topic).toList();
                if (matching.stream().anyMatch(x -> x.task().role() == Role.ALTERNATIVE)) continue;
                if (matching.stream().anyMatch(x -> x.failure() != null && (x.failure().retryable() || x.failure().category() == Category.TIMEOUT)))
                    out.add(task(Role.ALTERNATIVE, topic, "recover missing primary evidence for " + topic));

            }
            return List.copyOf(out);
        }

        private Task task(Role role, Topic topic, String query) {
            return new Task(role.name().toLowerCase(Locale.ROOT) + "-" + topic.name().toLowerCase(Locale.ROOT), role, topic, query);
        }
    }
}
