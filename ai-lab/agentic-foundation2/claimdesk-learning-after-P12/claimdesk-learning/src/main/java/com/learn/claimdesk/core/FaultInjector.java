package com.learn.claimdesk.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Makes a dependency fail on purpose, so tests can show how tools (P3) and, later, model calls
 * (P13) behave when the world is not perfect. A "target" is any name you choose, usually a tool
 * name. Code under test calls {@link #check} exactly where the real remote call would happen.
 * <pre>
 *   faults.failNext("find_claim_documents", Fault.TIMEOUT);   // the next call times out, then OK
 *   faults.failAlways("find_claim_documents", Fault.TIMEOUT); // the service is down
 * </pre>
 */
public class FaultInjector {

    public enum Fault {
        /** The call took too long and was abandoned. Whether it had an effect is UNKNOWN. */
        TIMEOUT,
        /** HTTP 429: too many requests. Retry later, with backoff. */
        RATE_LIMITED_429,
        /** HTTP 529: the service is overloaded. Retry later, with backoff. */
        OVERLOADED_529,
        /** The service answered "nothing found" although the data exists: a silent failure. */
        EMPTY_RESULT
    }

    /** Thrown by {@link #check} for faults that are errors. */
    public static class FaultException extends RuntimeException {
        private final Fault fault;

        public FaultException(Fault fault, String target) {
            super(switch (fault) {
                case TIMEOUT -> "Timed out after 5000 ms calling " + target;
                case RATE_LIMITED_429 -> "HTTP 429 Too Many Requests from " + target;
                case OVERLOADED_529 -> "HTTP 529 Overloaded from " + target;
                case EMPTY_RESULT -> "empty result from " + target; // never thrown, see check()
            });
            this.fault = fault;
        }

        public Fault fault() {
            return fault;
        }
    }

    private final Map<String, Deque<Fault>> planned = new HashMap<>();
    private final Map<String, Fault> permanent = new HashMap<>();
    private final List<String> log = new ArrayList<>();

    // Every public method is synchronized (P11): parallel subagents call check() at the same time.

    /** The next calls to the target fail with these faults, one per call, in order. */
    public synchronized FaultInjector failNext(String target, Fault... faults) {
        Deque<Fault> queue = planned.computeIfAbsent(target, t -> new ArrayDeque<>());
        for (Fault fault : faults) {
            queue.add(fault);
        }
        return this;
    }

    /** Every call to the target fails until {@link #heal} is called: an outage. */
    public synchronized FaultInjector failAlways(String target, Fault fault) {
        permanent.put(target, fault);
        return this;
    }

    public synchronized void heal(String target) {
        permanent.remove(target);
        planned.remove(target);
    }

    /**
     * Call this where the real remote call would happen.
     * @return true if the caller should behave as if the service returned an empty result
     * @throws FaultException for TIMEOUT, 429 and 529
     */
    public synchronized boolean check(String target) {
        Fault fault = permanent.get(target);
        Deque<Fault> queue = planned.get(target);
        if (fault == null && queue != null && !queue.isEmpty()) {
            fault = queue.poll();
        }
        if (fault == null) {
            return false;
        }
        log.add(target + ": " + fault);
        System.out.println("  [fault injected] " + target + " -> " + fault);
        if (fault == Fault.EMPTY_RESULT) {
            return true;
        }
        throw new FaultException(fault, target);
    }

    /** Every fault that fired, e.g. "approve_payout: TIMEOUT". */
    public synchronized List<String> log() {
        return List.copyOf(log);
    }
}
