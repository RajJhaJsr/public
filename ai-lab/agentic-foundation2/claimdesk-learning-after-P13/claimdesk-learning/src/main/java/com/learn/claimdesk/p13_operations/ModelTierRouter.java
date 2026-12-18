package com.learn.claimdesk.p13_operations;

/**
 * Picks a model per TASK, not one model for everything:
 * <pre>
 *   TRIAGE, LOOKUP     short, well defined, high volume  -> mock-haiku  (like Haiku 5.5:  $0.10 / $0.50 per MTok)
 *   COVERAGE, EXTRACT  everyday reading and reasoning    -> mock-sonnet (like Sonnet 5.5: $2 / $10)
 *   ASSESS (LOW)       a simple claim                    -> mock-sonnet
 *   ASSESS (HIGH)      large or suspicious claims        -> mock-opus   (like Opus 5.5:   $4 / $20)
 * </pre>
 * The triage result (from the cheap model) decides which assessor runs. With tiering off, everything goes to the
 * strongest model: the common "just use the best one" baseline the cost report compares against.
 */
public final class ModelTierRouter {

    public enum Task { TRIAGE, LOOKUP, COVERAGE, EXTRACT, ASSESS_LOW, ASSESS_HIGH }

    public static final String BASELINE = "mock-opus";

    private final boolean tiering;

    public ModelTierRouter(boolean tiering) {
        this.tiering = tiering;
    }

    public String modelFor(Task task) {
        if (!tiering) return BASELINE;
        return switch (task) {
            case TRIAGE, LOOKUP -> "mock-haiku";
            case COVERAGE, EXTRACT, ASSESS_LOW -> "mock-sonnet";
            case ASSESS_HIGH -> "mock-opus";
        };
    }

    /** The cheap model's verdict routes the expensive step. A wrong LOW costs quality, so triage errs towards HIGH. */
    public static Task assessTask(String triageReply) {
        return triageReply != null && triageReply.contains("COMPLEXITY: LOW") ? Task.ASSESS_LOW : Task.ASSESS_HIGH;
    }
}
