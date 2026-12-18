package com.example.research.core;

import java.time.LocalDate;
import java.util.*;
import java.math.BigDecimal;

/**
 * Explicit wire contracts; no model reasoning or implicit shared conversation.
 */
public final class Domain {
    private Domain() {
    }

    public enum Topic {REVENUE, RISK, LIQUIDITY}

    public enum Role {SEARCH, ANALYSIS, ALTERNATIVE, SYNTHESIS}

    public enum Status {SUCCESS, EMPTY, PARTIAL, FAILED}

    public enum Category {TRANSIENT, VALIDATION, PERMISSION, TIMEOUT, INTERNAL}

    public enum Scenario {NORMAL, RECOVERABLE, OUTAGE, EMPTY, TIMEOUT, DENIED}

    public record Definition(Role role, String description, String systemPrompt, Set<String> allowedTools) {
        public Definition {
            allowedTools = Set.copyOf(allowedTools);
        }
    }

    public record Request(String question, Set<Topic> topics, Scenario scenario) {
        public Request {
            Objects.requireNonNull(question);
            topics = Set.copyOf(topics);
            Objects.requireNonNull(scenario);
            if (question.isBlank() || topics.isEmpty())
                throw new IllegalArgumentException("Question and scope required");
        }
    }

    public record Task(String id, Role role, Topic topic, String query) {
        public Task {
            Objects.requireNonNull(id);
            Objects.requireNonNull(role);
            Objects.requireNonNull(topic);
            Objects.requireNonNull(query);
            if (id.isBlank() || query.isBlank()) throw new IllegalArgumentException("Invalid task");
        }
    }

    public record Source(String id, String url, String document, int page, String excerpt, LocalDate published,
                         LocalDate collected, String method) {
        public Source {
            Objects.requireNonNull(id);
            Objects.requireNonNull(url);
            Objects.requireNonNull(document);
            Objects.requireNonNull(excerpt);
            Objects.requireNonNull(published);
            Objects.requireNonNull(collected);
            Objects.requireNonNull(method);
            if (page < 1 || excerpt.isBlank()) throw new IllegalArgumentException("Source evidence required");
        }
    }

    public record Claim(String id, Topic topic, String metric, BigDecimal value, String unit, String period,
                        String characterization, List<Source> sources) {
        public Claim {
            Objects.requireNonNull(id);
            Objects.requireNonNull(topic);
            Objects.requireNonNull(metric);
            Objects.requireNonNull(value);
            Objects.requireNonNull(unit);
            Objects.requireNonNull(period);
            Objects.requireNonNull(characterization);
            sources = List.copyOf(sources);
            if (sources.isEmpty()) throw new IllegalArgumentException("Claim must cite source");
        }

        public String comparisonKey() {
            return topic + "|" + metric + "|" + unit + "|" + period;
        }
    }

    public record Failure(Category category, boolean retryable, String code, String message, String attemptedQuery,
                          int attempts, String alternative) {
        public Failure {
            if (attempts < 1) throw new IllegalArgumentException("Attempts required");
        }
    }

    public record Result(Task task, Status status, List<Claim> claims, Failure failure) {
        public Result {
            Objects.requireNonNull(task);
            Objects.requireNonNull(status);
            claims = List.copyOf(claims);
            if (claims.stream().anyMatch(c -> c.topic() != task.topic()))
                throw new IllegalArgumentException("Out-of-scope claim");
            if ((status == Status.SUCCESS && (claims.isEmpty() || failure != null)) || (status == Status.EMPTY && (!claims.isEmpty() || failure != null)) || (status == Status.PARTIAL && (claims.isEmpty() || failure == null)) || (status == Status.FAILED && (!claims.isEmpty() || failure == null)))
                throw new IllegalArgumentException("Inconsistent result");
        }

        public static Result of(Task t, List<Claim> c) {
            return new Result(t, c.isEmpty() ? Status.EMPTY : Status.SUCCESS, c, null);
        }

        public static Result error(Task t, List<Claim> c, Failure f) {
            return new Result(t, c.isEmpty() ? Status.FAILED : Status.PARTIAL, c, f);
        }
    }

    public record Context(String question, Topic scope, List<Claim> relevantFacts) {
        public Context {
            relevantFacts = List.copyOf(relevantFacts);
            if (relevantFacts.stream().anyMatch(c -> c.topic() != scope))
                throw new IllegalArgumentException("Context scope violation");
        }

        public static Context forTask(Request request, Task t, List<Claim> previous) {
            return new Context(request.question(), t.topic(), previous.stream().filter(c -> c.topic() == t.topic()).toList());
        }
    }

    public record Conflict(String key, List<Claim> alternatives) {
        public Conflict {
            alternatives = List.copyOf(alternatives);
        }
    }

    public record Snapshot(String id, String parent, Request request, List<Result> results) {
        public Snapshot {
            Objects.requireNonNull(id);
            Objects.requireNonNull(request);
            results = List.copyOf(results);
        }

        public Snapshot fork(String child) {
            if (child.equals(id) || child.isBlank()) throw new IllegalArgumentException("New branch ID required");
            return new Snapshot(child, id, request, results);
        }

        public Snapshot append(List<Result> batch) {
            var all = new ArrayList<>(results);
            all.addAll(batch);
            return new Snapshot(id, parent, request, all);
        }
    }

    public record Report(List<Claim> established, List<Conflict> contested, Map<Topic, String> coverage,
                         List<Failure> failures, String markdown) {
        public Report {
            established = List.copyOf(established);
            contested = List.copyOf(contested);
            coverage = Map.copyOf(coverage);
            failures = List.copyOf(failures);
        }
    }
}
