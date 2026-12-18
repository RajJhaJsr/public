package com.learn.claimdesk.p10_multiagent;

import java.util.List;

/**
 * One agent, as data: everything that makes a "researcher" different from a "payments checker" is here, the code
 * that runs them is the same ({@link SubagentRunner}).
 *
 * @param name         what the coordinator writes in spawn_subagent, e.g. "weather"
 * @param description  what the agent is for; the COORDINATOR reads it to decide whom to spawn, just like a model
 *                     reads a tool description to decide which tool to call
 * @param systemPrompt the agent's rules and output format; its whole world, together with the task it is given
 * @param allowedTools the ONLY tools it gets. Fewer tools = more reliable choices and no work outside its role
 */
public record AgentDefinition(String name, String description, String systemPrompt, List<String> allowedTools) {

    public static final String SPAWN_TOOL = "spawn_subagent";

    /** Spawning is just a tool. Whoever does not have it cannot start other agents. */
    public boolean canSpawn() {
        return allowedTools.contains(SPAWN_TOOL);
    }
}
