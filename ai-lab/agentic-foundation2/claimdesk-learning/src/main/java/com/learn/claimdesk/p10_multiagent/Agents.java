package com.learn.claimdesk.p10_multiagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.core.io.ClassPathResource;

/**
 * The agent definitions for investigating a suspicious large claim. Each system prompt starts with "ROLE: name"
 * (the mock keys its rules on it) and ends with the same handoff format, so every agent reports the same way.
 */
public final class Agents {

    public static final String COORDINATOR = "coordinator";
    public static final String POLICY = "policy-history";
    public static final String PAYMENTS = "payments";
    public static final String SHOP = "repair-shop";
    public static final String WEATHER = "weather";
    public static final String PRIOR = "prior-claims";
    public static final String SYNTHESIS = "synthesis";
    public static final String SINGLE = "single-investigator";

    /** The five specialists that dig. The synthesis agent only combines and checks what they found. */
    public static final List<String> SPECIALISTS = List.of(POLICY, PAYMENTS, SHOP, WEATHER, PRIOR);

    // Same format for everyone: findings separate from their sources, plus what is still open.
    private static final String HANDOFF_FORMAT = """

            Reply with JSON only, in this shape:
            {"agent":"<your name>","scope":"<what you covered>",
             "findings":[{"statement":"...","source":{"sourceId":"...","system":"...","date":"YYYY-MM-DD"}}],
             "gaps":["what you could not settle, and why"]}
            Every finding has a source. Report only your scope; "nothing found" is a valid finding.""";

    private Agents() {
    }

    public static List<AgentDefinition> subagents() {
        return List.of(
                agent(POLICY, "Policy history: when the policy started and every change to cover or limits.",
                        "You check the history of one insurance policy around a claim.", "get_policy_history"),
                agent(PAYMENTS, "Payments: earlier payouts, requested payments, payee and bank detail changes.",
                        "You check payments made or requested for a policyholder.", "list_payouts"),
                agent(SHOP, "Repair shop: the repairer's standing and its invoices, incl. invoices reused on claims.",
                        "You check repair firms and the invoices they send us.", "get_repair_shop",
                        "list_shop_invoices"),
                agent(WEATHER, "Weather: recorded storms, cold snaps and floods around a loss date.",
                        "You check whether recorded weather fits the cause of a loss.", "get_weather_events"),
                agent(PRIOR, "Prior claims: the policyholder's earlier claims from the claims archive.",
                        "You check a policyholder's earlier claims.", "list_prior_claims"),
                synthesis("verify_fact"));
    }

    /**
     * The synthesis agent combines handoffs into one report. It gets ONE small tool: verify_fact, to check a cited
     * value against its source record. It does not get the data tools: re-investigating is not its job.
     */
    static AgentDefinition synthesis(String... tools) {
        return agent(SYNTHESIS, "Synthesis: combines handoffs into one cited report and lists the gaps.",
                "You combine findings from other agents into one report. Do not investigate yourself.", tools);
    }

    /** Stage 3's mistake on purpose: the synthesis agent with every data tool "just in case". */
    public static AgentDefinition synthesisWithAllTools() {
        List<String> all = new ArrayList<>(List.of("verify_fact"));
        all.addAll(InvestigationTools.DATA_TOOLS);
        return synthesis(all.toArray(String[]::new));
    }

    /** The hub. Its tools: read the claim, and spawn subagents. Its prompt states a goal, not a procedure. */
    public static AgentDefinition coordinator() {
        StringBuilder catalogue = new StringBuilder();
        for (AgentDefinition agent : subagents()) {
            catalogue.append("- ").append(agent.name()).append(": ").append(agent.description()).append('\n');
        }
        String system = PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/v1/coordinator-system.st"))
                .variables(Map.of("insurer", "Kestrel Mutual", "agents", catalogue.toString().strip()))
                .build()
                .render();
        return new AgentDefinition(COORDINATOR, "Leads an investigation by delegating to subagents.", system,
                List.of("get_claim", AgentDefinition.SPAWN_TOOL));
    }

    /** Stage 5's baseline: ONE agent with every data tool and one growing context. */
    public static AgentDefinition singleInvestigator() {
        List<String> tools = new ArrayList<>(List.of("get_claim"));
        tools.addAll(InvestigationTools.DATA_TOOLS);
        return new AgentDefinition(SINGLE, "Investigates a claim alone.", "ROLE: " + SINGLE + "\nYou investigate "
                + "suspicious claims alone, with all data tools. Cite a record id for every finding.", tools);
    }

    private static AgentDefinition agent(String name, String description, String job, String... tools) {
        return new AgentDefinition(name, description, "ROLE: " + name + "\n" + job + HANDOFF_FORMAT, List.of(tools));
    }
}
