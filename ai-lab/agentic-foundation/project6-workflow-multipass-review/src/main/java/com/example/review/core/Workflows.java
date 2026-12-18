package com.example.review.core;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static com.example.review.core.Domain.*;

/**
 * Application-controlled workflow composition. No hidden shared model conversation or multi-agent runtime.
 */
public final class Workflows {
    public record Task(String name, List<String> files, boolean integration) {
        public Task {
            files = List.copyOf(files);
        }
    }

    public record Pass(List<Finding> findings, List<Failure> failures, List<String> completed) {
        public Pass {
            findings = List.copyOf(findings);
            failures = List.copyOf(failures);
            completed = List.copyOf(completed);
        }
    }

    public record Adaptive(List<Task> initial, List<Task> discovered, Pass result) {
    }

    private final CaseDocuments repo;
    private final Supplier<ReviewModel> models;
    private final int concurrency;
    private final Duration timeout;

    public Workflows(CaseDocuments repo, Supplier<ReviewModel> models, int concurrency, Duration timeout) {
        if (concurrency < 1 || timeout.isZero() || timeout.isNegative() || timeout.toMillis() < 1)
            throw new IllegalArgumentException("Invalid execution budget");
        this.repo = repo;
        this.models = models;
        this.concurrency = concurrency;
        this.timeout = timeout;
    }

    public String augmented(String question) {
        return models.get().summarize(question + "\n" + repo.context(List.of("BusinessCase.md")));
    }

    public String chain(String question) {
        String first = augmented(question);
        return models.get().summarize("Summarize the previous step into actionable business decision checks:\n" + first);
    }

    public Criteria routed(String question, Criteria base) {
        Routing decision = models.get().route(question);
        if (decision == null || decision.route() == null) throw new IllegalStateException("Invalid route");
        var enabled = EnumSet.noneOf(Category.class);
        enabled.addAll(base.enabled());
        switch (decision.route()) {
            case FINANCIAL -> enabled.retainAll(Set.of(Category.FINANCIAL));
            case STRATEGIC -> enabled.retainAll(Set.of(Category.STRATEGIC_FIT, Category.DELIVERY, Category.ASSUMPTION));
            case FULL -> {
            }
        }
        return new Criteria(enabled);
    }

    public List<Task> localPlan() {
        return repo.files().stream().map(s -> new Task("document:" + s.name(), List.of(s.name()), false)).toList();
    }

    public Task crossDocuments() {
        return new Task("cross-document", repo.files().stream().map(BusinessDocument::name).toList(), true);
    }

    private Findings execute(Task t, Criteria c) {
        var sources = t.files().stream().map(repo::file).toList();
        var m = models.get();
        return Objects.requireNonNull(t.integration() ? m.integration(sources, c) : m.local(sources.getFirst(), c));
    }

    public Pass sequential(List<Task> tasks, Criteria c) {
        var f = new ArrayList<Finding>();
        var errors = new ArrayList<Failure>();
        var done = new ArrayList<String>();
        // Each task is independently bounded; stop on interruption, retain partial results.
        for (var t : tasks) {
            var p = parallel(List.of(t), c);
            f.addAll(p.findings());
            errors.addAll(p.failures());
            done.addAll(p.completed());
            if (Thread.currentThread().isInterrupted()) break;
        }
        return new Pass(f, errors, done);
    }

    public Pass parallel(List<Task> tasks, Criteria c) {
        if (tasks.isEmpty()) return new Pass(List.of(), List.of(), List.of());
        var f = new ArrayList<Finding>();
        var errors = new ArrayList<Failure>();
        var done = new ArrayList<String>();
        var pool = Executors.newFixedThreadPool(Math.min(concurrency, tasks.size()), r -> {
            var t = new Thread(r, "review-worker");
            t.setDaemon(true);
            return t;
        });
        try {
            var jobs = tasks.stream().<Callable<Findings>>map(t -> () -> execute(t, c)).toList();
            var results = pool.invokeAll(jobs, timeout.toMillis(), TimeUnit.MILLISECONDS);
            for (int i = 0; i < results.size(); i++) {
                var name = tasks.get(i).name();
                try {
                    f.addAll(results.get(i).get().findings());
                    done.add(name);
                } catch (CancellationException e) {
                    errors.add(new Failure(name, "TIMEOUT"));
                } catch (ExecutionException e) {
                    errors.add(new Failure(name, "MODEL_FAILURE: " + e.getCause().getClass().getSimpleName()));
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            for (var t : tasks) errors.add(new Failure(t.name(), "INTERRUPTED"));
        } finally {
            pool.shutdownNow();
        }
        return new Pass(f, errors, done);
    }

    public Pass fixed(Criteria criteria) {
        var local = parallel(localPlan(), criteria);
        if (Thread.currentThread().isInterrupted())
            return merge(local, new Pass(List.of(), List.of(new Failure("integration", "SKIPPED_INTERRUPTED")), List.of()));
        return merge(local, sequential(List.of(crossDocuments()), criteria));
    }

    public static Pass merge(Pass a, Pass b) {
        var f = new ArrayList<>(a.findings());
        f.addAll(b.findings());
        var e = new ArrayList<>(a.failures());
        e.addAll(b.failures());
        var d = new ArrayList<>(a.completed());
        d.addAll(b.completed());
        return new Pass(f, e, d);
    }

    /**
     * Map structure, begin with entry point, and grow task plan from discovered dependencies and findings.
     */
    public Adaptive adaptive(Criteria c, int maxTasks) {
        if (maxTasks < 1) throw new IllegalArgumentException("Invalid task cap");
        var first = new Task("document:BusinessCase.md", List.of("BusinessCase.md"), false);
        var initial = List.of(first);
        var total = sequential(initial, c);
        var additional = new ArrayList<Task>();
        var visited = new LinkedHashSet<String>();
        visited.add(first.files().getFirst());
        var queue = new ArrayDeque<>(repo.file(first.files().getFirst()).dependencies());
        while (!queue.isEmpty() && visited.size() < maxTasks && !Thread.currentThread().isInterrupted()) {
            var next = queue.removeFirst();
            if (!visited.add(next)) continue;
            var task = new Task("local:" + next, List.of(next), false);
            additional.add(task);
            var pass = sequential(List.of(task), c);
            total = merge(total, pass);
            // Dependencies found through the mapped structure, with related evidence prioritized.
            for (var finding : pass.findings())
                for (var evidence : finding.related())
                    if (!visited.contains(evidence.file())) queue.addFirst(evidence.file());
            queue.addAll(repo.file(next).dependencies());
        }
        // Integration is discovered only after exploring the entry point's dependency edge; budget includes this task.
        if (visited.size() > 1 && visited.size() < maxTasks && !Thread.currentThread().isInterrupted()) {
            var cross = new Task("adaptive-integration", List.copyOf(visited), true);
            additional.add(cross);
            total = merge(total, sequential(List.of(cross), c));
        } else
            total = merge(total, new Pass(List.of(), List.of(new Failure("adaptive-integration", "TASK_BUDGET_OR_INCOMPLETE_SCOPE")), List.of()));
        if (!queue.isEmpty())
            total = merge(total, new Pass(List.of(), List.of(new Failure("adaptive-coverage", "UNEXPLORED_DEPENDENCIES")), List.of()));
        return new Adaptive(initial, List.copyOf(additional), total);
    }

    public Report verify(Pass pass, Criteria criteria, double threshold) {
        if (!Criteria.score(threshold)) throw new IllegalArgumentException("Invalid threshold");
        var reviews = new ArrayList<Review>();
        var failures = new ArrayList<>(pass.failures());
        var candidates = new LinkedHashMap<String, Finding>();
        for (var f : pass.findings()) {
            if (!Criteria.valid(f, repo)) {
                failures.add(new Failure("candidate", "INVALID_EVIDENCE_OR_SHAPE"));
                continue;
            }
            if (!criteria.allowed(f)) {
                reviews.add(new Review(f, new Verdict(Disposition.REJECTED, 1, "Category disabled by host policy"), ReviewRoute.DISMISSED));
                continue;
            }
            // Do not let duplicate high self-confidence replace earlier evidence; first seen stable order.
            candidates.putIfAbsent(f.key(), f);
        }
        for (var f : candidates.values()) {
            var names = new LinkedHashSet<String>();
            names.add(f.evidence().file());
            f.related().forEach(e -> names.add(e.file()));
            var sources = names.stream().map(repo::file).toList();
            Verdict verdict;
            // A fresh model instance sees the candidate and evidence, not original generation reasoning/history.
            try {
                verdict = boundedVerify(f, sources, criteria);
                if (verdict == null || verdict.disposition() == null || !Criteria.score(verdict.confidence()) || verdict.reason() == null || verdict.reason().isBlank())
                    throw new IllegalStateException("Invalid verdict");
            } catch (RuntimeException ex) {
                failures.add(new Failure("verify:" + f.id(), ex.getClass().getSimpleName()));
                verdict = new Verdict(Disposition.UNCERTAIN, 0, "Verification unavailable");
            }
            var route = verdict.disposition() == Disposition.REJECTED && verdict.confidence() >= threshold ? ReviewRoute.DISMISSED : verdict.disposition() == Disposition.CONFIRMED && verdict.confidence() >= threshold ? ReviewRoute.REPORT : ReviewRoute.HUMAN_REVIEW;
            reviews.add(new Review(f, verdict, route));
        }
        return new Report(reviews, failures, pass.completed());
    }

    private Verdict boundedVerify(Finding f, List<BusinessDocument> sources, Criteria c) {
        var ex = Executors.newSingleThreadExecutor(r -> {
            var t = new Thread(r, "independent-reviewer");
            t.setDaemon(true);
            return t;
        });
        var future = ex.submit(() -> models.get().verify(f, sources, c));
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("Verification failed", e);
        } finally {
            future.cancel(true);
            ex.shutdownNow();
        }
    }
}
