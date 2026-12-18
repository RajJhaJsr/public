package com.learn.claimdesk.p08_workflows;

import java.util.List;

/**
 * The small records every P8 workflow passes around. The model returns them through ChatClient
 * {@code .entity(...)}, so each one is also the JSON shape the "model" is asked to write.
 */
public final class Findings {

    private Findings() {
    }

    /**
     * How bad a finding is. Each level has a concrete example in {@link ReviewCriteria}: the examples, not
     * the level names, are what make a reviewer consistent.
     */
    public enum Severity {
        CRITICAL, MAJOR, MINOR
    }

    /**
     * ONE format for every finding, from every workflow, so findings can be counted, sorted and routed.
     *
     * @param location   where the problem is: coverage, amount, letter, or cross-claim
     * @param patternTag a short stable tag such as "deductible-not-applied": lets you count how often each kind
     *                   of finding appears and how often people dismiss it (P9's feedback loop)
     * @param confidence 0.0-1.0, how sure the reviewer is. Low-confidence findings go to a person, not a report
     */
    public record Finding(String claimId, String location, String issue, Severity severity, String suggestedFix,
            String patternTag, double confidence) {
    }

    /**
     * What one review step returns: its findings plus a note for the NEXT step. The note is how a chain passes
     * facts forward, e.g. "Covered under escape of water; deductible 250".
     */
    public record StepResult(List<Finding> findings, String carryForward) {
    }

    /**
     * The planner's current view (dynamic decomposition): the next steps in priority order, and the answer once
     * it has one. A non-null answer with no steps left means "done".
     */
    public record Plan(List<String> nextSteps, String reasoning, String answer) {
    }

    /** The evaluator's verdict on a letter draft: passed, or the exact problems to fix. */
    public record LetterCheck(boolean passed, List<String> problems) {
    }
}
