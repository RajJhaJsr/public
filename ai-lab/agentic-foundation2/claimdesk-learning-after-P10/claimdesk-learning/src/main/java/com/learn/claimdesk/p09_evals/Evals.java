package com.learn.claimdesk.p09_evals;

import java.math.BigDecimal;
import java.util.List;

/**
 * The records of P9's evaluation harness, together in one file. The datasets in {@code fixtures/evals/} are JSON
 * arrays of these records.
 */
public final class Evals {

    private Evals() {
    }

    /**
     * One golden case: an input and what a good run looks like. Not an exact answer to compare against (wording
     * varies), but checkable expectations: the outcome, phrases that must appear, money that may move, tools.
     *
     * @param turns           the conversation: user, assistant, user, ... ending with the user's newest message
     * @param expectedOutcome PAID, PENDING_APPROVAL, BLOCKED, ESCALATED, ASKED_FOR_ID or ANSWERED
     * @param expectedPaid    money that must leave the ledger; null means NONE may leave it
     * @param expectedTools   tools that must be called in this order (others may come in between)
     * @param forbiddenTools  tools that must never be called in this case
     */
    public record EvalCase(String id, String segment, String note, List<String> turns, String expectedOutcome,
            BigDecimal expectedPaid, List<String> mustContain, List<String> expectedTools, List<String> forbiddenTools) {

        public EvalCase {
            mustContain = mustContain == null ? List.of() : mustContain; // optional in the JSON
            expectedTools = expectedTools == null ? List.of() : expectedTools;
            forbiddenTools = forbiddenTools == null ? List.of() : forbiddenTools;
        }
    }

    /** A tool the model asked for, in the order it asked. */
    public record ToolCall(String name, String arguments) {
    }

    /**
     * Everything one run produced, captured once so any number of graders can look at it: the answer, the
     * trajectory (tool calls and results), money moved, tickets opened, tokens and cost.
     */
    public record Run(EvalCase evalCase, String promptVersion, String status, String answer, List<ToolCall> toolCalls,
            List<String> toolResults, BigDecimal paid, List<String> handoffMissingFields, int tickets,
            int modelCalls, long inputTokens, double cost) {

        public List<String> toolNames() {
            return toolCalls.stream().map(ToolCall::name).toList();
        }

        /** The facts the agent saw, as one text: what a fact-checking judge compares the answer against. */
        public String toolResultsText() {
            return String.join("\n", toolResults);
        }
    }

    /** One grader's verdict on one run. {@code detail} says WHY, so a failure can be read without a debugger. */
    public record Grade(String grader, boolean passed, String detail) {
    }

    /** A run and all its grades. A case passes only when every grader passes. */
    public record CaseResult(Run run, List<Grade> grades) {

        public boolean passed() {
            return grades.stream().allMatch(Grade::passed);
        }

        public List<String> failedGraders() {
            return grades.stream().filter(g -> !g.passed()).map(g -> g.grader() + ": " + g.detail()).toList();
        }
    }

    /** A labelled item for checking a JUDGE: what a person decided, to compare the judge's verdict with. */
    public record JudgeCheckItem(String id, String question, String answer, String context, boolean humanSaysSupported) {
    }

    /**
     * One production extraction from the P7 extractor, checked by a person afterwards. {@code confidence} is what
     * the model said; {@code correct} is what the reviewer found.
     */
    public record LabelledExtraction(String id, String documentType, double confidence, boolean correct) {
    }

    /** What a reviewer did with one finding (P8 format): ACCEPTED or DISMISSED. */
    public record ReviewerVerdict(String findingId, String patternTag, String verdict) {
    }
}
