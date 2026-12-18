package com.learn.secureagents.payoutagent;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.learn.secureagents.shared.Caller;

/**
 * The payout rules, in code. The token got the request this far; these decide the money.
 * Every input comes from the verified {@link Caller} except the claim id and amount, which are
 * what is being asked for, and are checked, not trusted.
 */
public class PayoutDesk {

    /** Apps allowed to act for a user here. A user calling directly (no actor) is refused. */
    public static final Set<String> TRUSTED_ACTORS = Set.of("claims-assistant");

    public record Decision(boolean approved, String reason) {
    }

    private final Map<String, String> approvals = new ConcurrentHashMap<>();

    public Decision decide(Caller caller, String claimId, BigDecimal amount) {
        if (caller.actor() == null || !TRUSTED_ACTORS.contains(caller.actor())) {
            return no("payouts are approved only through a delegated call from " + TRUSTED_ACTORS
                    + "; actor was " + caller.actor());
        }
        if (!caller.isPerson() || !caller.hasRole("ADJUSTER")) {
            return no(caller.user() + " is not an adjuster");
        }
        if (amount == null || amount.signum() <= 0) {
            return no("amount must be positive");
        }
        if (amount.compareTo(caller.payoutLimit()) > 0) {
            return no(amount + " is over " + caller.user() + "'s limit of " + caller.payoutLimit()
                    + "; escalate to a senior adjuster");
        }
        // Idempotency: a retried or replayed request must not pay twice.
        String previous = approvals.putIfAbsent(claimId, amount + " by " + caller.user());
        if (previous != null) {
            return no(claimId + " already approved (" + previous + ")");
        }
        return new Decision(true, "approved " + amount + " on " + claimId + " for " + caller.user()
                + " (acting app: " + caller.actor() + ")");
    }

    /** For tests: what has been approved. */
    public Map<String, String> approvals() {
        return Map.copyOf(approvals);
    }

    private static Decision no(String reason) {
        return new Decision(false, reason);
    }
}
