package com.learn.claimdesk.p10_multiagent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.p10_multiagent.Handoffs.Finding;
import com.learn.claimdesk.p10_multiagent.Handoffs.Handoff;

/**
 * The mock replies that are WRITTEN FROM THE PROMPT (P10Data holds the fixed ones): the synthesis report, the
 * coordinator's follow-up task and its final report. Like a real model, they can only use what is in the prompt.
 */
final class P10Replies {

    static final String REPAIRER_GAP = "Earlier claims CLM-0788 and CLM-0912 were found, but nobody checked who "
            + "repaired them. If it was AquaDry Restorations, that is a pattern across three claims.";

    private P10Replies() {
    }

    /** The synthesis agent's report: all findings with their sources, plus the gaps it can see. */
    static String synthesise(Prompt prompt) {
        String task = prompt.getUserMessage().getText();
        List<Finding> findings = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        if (task.contains(Handoffs.PROSE_MARKER)) {
            task.lines().filter(l -> l.startsWith("- ")).forEach(l -> findings.add(new Finding(l.substring(2), null)));
            gaps.add("The findings arrived as prose without sources: none of them can be cited or verified.");
            return Handoffs.json(new Handoff(Agents.SYNTHESIS, "report", findings, gaps));
        }
        String json = task.substring(task.indexOf(Handoffs.JSON_MARKER) + Handoffs.JSON_MARKER.length()).strip();
        Set<String> covered = new LinkedHashSet<>();
        for (Handoff handoff : Handoffs.JSON.readValue(json, Handoff[].class)) {
            findings.addAll(handoff.findings());
            gaps.addAll(handoff.gaps());
            covered.add(handoff.agent());
        }
        Agents.SPECIALISTS.stream().filter(a -> !covered.contains(a))
                .forEach(a -> gaps.add("No findings from " + a + ": that area was not covered."));
        // SIMULATION of reading across agents: two handoffs together raise a question neither of them answered.
        if (mentions(findings, "CLM-0788") && !mentions(findings, "INV-AD-3102")) {
            gaps.add(REPAIRER_GAP);
        }
        return Handoffs.json(new Handoff(Agents.SYNTHESIS, "report", findings, gaps));
    }

    /** A targeted follow-up: one gap, the agent that can close it, and the earlier findings it needs. */
    static String followUpTask(Prompt coordinatorPrompt) {
        Handoff synthesis = last(spawnResults(coordinatorPrompt));
        StringBuilder task = new StringBuilder("Goal: close this gap from the synthesis report: ")
                .append(synthesis.gaps().get(0)).append('\n').append(P10Data.FACTS)
                .append("Earlier findings from other agents (you cannot see their work, so here they are):\n");
        for (Handoff h : specialistHandoffs(coordinatorPrompt)) {
            if (h.agent().equals(Agents.PRIOR)) {
                lines(h.findings()).forEach(line -> task.append("- ").append(line).append('\n'));
            }
        }
        return task.append("Quality bar: cite the invoice for every statement; say clearly if AquaDry did not "
                + "repair them.").toString();
    }

    static String finalReport(Prompt coordinatorPrompt) {
        Handoff synthesis = last(spawnResults(coordinatorPrompt));
        return "INVESTIGATION REPORT - CLM-1010 (claimed 18,400)\n- " + String.join("\n- ", lines(synthesis.findings()))
                + "\nRecommendation: refer to the counter-fraud team; hold payment PAY-7310 until the bank change "
                + "and the AquaDry invoices are explained.";
    }

    static String simpleAnswer(Prompt coordinatorPrompt) {
        return "Yes. Earlier claims for PH-008:\n- "
                + String.join("\n- ", lines(last(spawnResults(coordinatorPrompt)).findings()));
    }

    /** Every handoff that came back to the coordinator so far, read from its own history. */
    static List<Handoff> spawnResults(Prompt prompt) {
        List<Handoff> handoffs = new ArrayList<>();
        for (Message message : prompt.getInstructions()) {
            if (message instanceof ToolResponseMessage results) {
                results.getResponses().stream()
                        .filter(r -> r.name().equals(AgentDefinition.SPAWN_TOOL) && !r.responseData().startsWith("ERROR"))
                        .forEach(r -> handoffs.add(Handoffs.parse(r.responseData())));
            }
        }
        return handoffs;
    }

    static List<Handoff> specialistHandoffs(Prompt prompt) {
        return spawnResults(prompt).stream().filter(h -> !h.agent().equals(Agents.SYNTHESIS)).toList();
    }

    private static boolean mentions(List<Finding> findings, String text) {
        return findings.stream().anyMatch(f -> f.statement().contains(text));
    }

    private static List<String> lines(List<Finding> findings) {
        return findings.stream().map(Finding::toString).toList();
    }

    private static Handoff last(List<Handoff> handoffs) {
        return handoffs.get(handoffs.size() - 1);
    }
}
