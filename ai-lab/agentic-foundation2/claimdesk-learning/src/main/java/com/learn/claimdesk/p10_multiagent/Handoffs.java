package com.learn.claimdesk.p10_multiagent;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.tool.annotation.ToolParam;

import tools.jackson.databind.json.JsonMapper;

/**
 * Everything that travels between the coordinator and its subagents. The hub-and-spoke rule: a subagent never
 * talks to another subagent; every task goes out from the coordinator and every handoff comes back to it.
 */
public final class Handoffs {

    static final JsonMapper JSON = JsonMapper.builder().build();

    private Handoffs() {
    }

    /**
     * The input of the spawn_subagent tool. {@code task} is the ONLY thing the subagent will see besides its own
     * system prompt, so it has to carry every fact and earlier finding the subagent needs.
     */
    public record SpawnRequest(
            @ToolParam(description = "Name of the agent to start, exactly as listed, e.g. weather") String agent,
            @ToolParam(description = "The complete task: goal, facts (ids, dates, names), scope, quality bar, "
                    + "and earlier findings with their sources. The agent sees nothing else.") String task) {
    }

    /** Where a finding came from. Kept APART from the statement, so attribution survives every summary. */
    public record Source(String sourceId, String system, LocalDate date) {

        @Override
        public String toString() {
            return "[" + sourceId + " | " + system + " | " + date + "]";
        }
    }

    /** One thing an agent established. {@code source} is null when it arrived as prose and was lost. */
    public record Finding(String statement, Source source) {

        @Override
        public String toString() {
            return statement + " " + (source == null ? "[no source]" : source);
        }
    }

    /** What a subagent sends back: what it found (with sources) and what it could NOT settle. */
    public record Handoff(String agent, String scope, List<Finding> findings, List<String> gaps) {
    }

    /** One coordinator reply that spawned subagents, and the handoffs that came back. */
    public record Round(int number, List<SpawnRequest> spawns, List<Handoff> handoffs) {
    }

    /** A whole coordinator run: the question, the final reply and every round of delegation. */
    public record Investigation(String question, String report, List<Round> rounds) {

        public int subagentRuns() {
            return rounds.stream().mapToInt(r -> r.spawns().size()).sum();
        }
    }

    // ------------------------------------------------------------------ what the synthesis agent receives

    static final String JSON_MARKER = "HANDOFFS (JSON):";
    static final String PROSE_MARKER = "HANDOFFS (prose):";

    /** The structured way: findings and their sources go over as data. Nothing has to be re-typed or guessed. */
    public static String synthesisTask(List<Handoff> handoffs) {
        return """
                Goal: one report on claim CLM-1010 for the counter-fraud team. Keep every finding with its source.
                Quality bar: verify the facts that drive the conclusion; list as gaps the areas nobody covered and
                the questions the findings raise but do not answer.
                """ + JSON_MARKER + "\n" + JSON.writeValueAsString(handoffs);
    }

    /**
     * The tempting way: each agent "summarises in a few sentences". It reads well, but the source ids and dates
     * are gone, and nothing downstream can cite or check a single line.
     */
    public static String proseSynthesisTask(List<Handoff> handoffs) {
        List<String> lines = new ArrayList<>();
        for (Handoff handoff : handoffs) {
            handoff.findings().forEach(f -> lines.add("- " + f.statement()));
        }
        return "Goal: one report on claim CLM-1010 for the counter-fraud team.\n" + PROSE_MARKER + "\n"
                + String.join("\n", lines);
    }

    static Handoff parse(String json) {
        return JSON.readValue(json, Handoff.class);
    }

    static String json(Object value) {
        return JSON.writeValueAsString(value);
    }
}
