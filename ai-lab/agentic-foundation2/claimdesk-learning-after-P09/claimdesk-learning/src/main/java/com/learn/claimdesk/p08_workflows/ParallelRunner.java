package com.learn.claimdesk.p08_workflows;

import java.util.ArrayList;
import java.util.Collections;
import java.util.TreeMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Parallelisation, two ways.
 * <ul>
 * <li><b>Sectioning</b>: split a job into INDEPENDENT parts and run them at once; results are merged by code.
 * Only safe when no part needs another part's output.</li>
 * <li><b>Voting</b>: run the SAME task several times and take the majority. The agreement rate is a useful
 * signal on its own: a 3-2 split means "borderline, ask a person".</li>
 * </ul>
 * Model calls spend their time waiting on the network, so virtual threads (Java 21) are a good fit: one cheap
 * thread per call, no pool to size.
 */
public final class ParallelRunner {

    /** The majority answer, how many votes each answer got, and the share that agreed with the winner. */
    public record Vote(String winner, Map<String, Integer> counts, double agreement) {
    }

    private ParallelRunner() {
    }

    /** Runs every task at once and returns the results in the SAME order as the tasks, whatever finished first. */
    public static <T> List<T> sections(List<Callable<T>> tasks) {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<T>> futures = executor.invokeAll(tasks); // waits until all are done
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for sections", e);
        }
        catch (ExecutionException e) {
            // One failed section fails the whole run here. P11 shows how to keep the others' results instead.
            throw new IllegalStateException("A section failed: " + e.getCause().getMessage(), e.getCause());
        }
    }

    /**
     * Asks the same question {@code times} times in parallel and counts the answers.
     * Use an odd number so there is always a majority between two answers.
     */
    public static Vote vote(Callable<String> task, int times) {
        List<String> answers = sections(Collections.nCopies(times, task));
        Map<String, Integer> counts = new TreeMap<>(); // sorted, so the printout is stable whatever finished first
        for (String answer : answers) {
            counts.merge(answer, 1, Integer::sum);
        }
        String winner = null;
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (winner == null || entry.getValue() > counts.get(winner)) {
                winner = entry.getKey();
            }
        }
        return new Vote(winner, counts, (double) counts.get(winner) / times);
    }
}
