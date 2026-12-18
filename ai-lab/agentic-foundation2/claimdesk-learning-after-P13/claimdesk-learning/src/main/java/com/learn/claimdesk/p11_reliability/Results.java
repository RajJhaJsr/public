package com.learn.claimdesk.p11_reliability;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import com.learn.claimdesk.p10_multiagent.Handoffs.Source;

import tools.jackson.databind.json.JsonMapper;

/**
 * What travels from subagents to the coordinator in a long scan, as plain records. The shape is the lesson:
 * a result always says how much of its scope it covered, and a failure is DATA (what failed, what was tried,
 * what is missing, what else could be done), never an exception that kills the run or an empty "success".
 */
public final class Results {

    public static final JsonMapper JSON = JsonMapper.builder().build();

    private Results() {
    }

    public enum Status { COMPLETE, PARTIAL, FAILED }

    /**
     * One established fact with its provenance. subject + attribute name the fact ("CLM-5042" / "DUPLICATE_REF",
     * "AquaDry Restorations" / "registered address"), so the coordinator can line up two sources on the SAME fact.
     * The source (record id, system, date) is P10's {@link Source}: kept apart from the text so it survives summaries.
     *
     * @param shop   the repair shop the finding is about (this scan is about shops)
     * @param amount the invoice amount, or null for facts that are not money
     */
    public record Finding(String subject, String attribute, String value, String shop, BigDecimal amount,
            Source source) {

        @Override
        public String toString() {
            return subject + " " + attribute + ": " + value + " " + source;
        }
    }

    /**
     * A failure the subagent could NOT fix itself (it already retried transient errors). Everything the coordinator
     * needs to decide what to do next, instead of "operation failed".
     *
     * @param failureType  e.g. SOURCE_UNAVAILABLE (retries exhausted) or AGENT_FAILED (the agent itself broke)
     * @param source       what failed, e.g. invoices-db/B4/page-3
     * @param attempted    what was tried, e.g. "attempt 1: TIMEOUT", "attempt 2: TIMEOUT", ...
     * @param notCovered   the part of the scope that has NO result, e.g. CLM-5351..CLM-5400
     * @param alternatives other ways to get the missing part; the coordinator (or a person) chooses
     */
    public record SubagentError(String failureType, String source, List<String> attempted, String notCovered,
            List<String> alternatives) {
    }

    /**
     * What one subagent hands back. {@code itemsChecked} vs {@code itemsInScope} is what tells "scanned 100 claims,
     * nothing found" apart from "scanned nothing": both have zero findings.
     */
    public record SubagentResult(String agent, String scope, int itemsChecked, int itemsInScope,
            List<Finding> findings, SubagentError error) {

        /** Derived, never stored: a result cannot claim COMPLETE while it carries an error. */
        public Status status() {
            if (error == null) {
                return Status.COMPLETE;
            }
            return itemsChecked > 0 ? Status.PARTIAL : Status.FAILED;
        }

        public static SubagentResult failed(String agent, String scope, int itemsInScope, SubagentError error) {
            return new SubagentResult(agent, scope, 0, itemsInScope, List.of(), error);
        }

        public String oneLine() {
            return String.format("%-28s %3d/%-3d checked  %-8s %d finding(s)%s", scope, itemsChecked, itemsInScope,
                    status(), findings.size(), error == null ? "" : "  error: " + error.failureType() + " at "
                            + error.source() + ", not covered " + error.notCovered());
        }
    }

    /**
     * The hand-over between two phases of a long job. Built from the scratchpad FILE, so it survives a crash or a
     * context reset, and it is the only thing from phase 1 that the next phase's agents see.
     */
    public record PhaseSummary(int phase, String goal, List<String> coverage, List<String> keyFindings,
            List<String> openQuestions, List<String> shopsToCheck) {

        public String render() {
            List<String> lines = new ArrayList<>();
            lines.add("PHASE " + phase + " SUMMARY - " + goal);
            lines.add("Coverage:");
            coverage.forEach(c -> lines.add("  " + c));
            lines.add("Key findings (each with its source):");
            keyFindings.forEach(f -> lines.add("  " + f));
            lines.add("Open questions:");
            openQuestions.forEach(q -> lines.add("  " + q));
            lines.add("Next: check the standing of " + String.join(", ", shopsToCheck));
            return String.join("\n", lines);
        }
    }
}
