package com.learn.claimdesk.p10_multiagent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

import com.learn.claimdesk.p08_workflows.ParallelRunner;
import com.learn.claimdesk.p10_multiagent.Handoffs.Handoff;
import com.learn.claimdesk.p10_multiagent.Handoffs.SpawnRequest;

/**
 * Runs subagents. One ChatClient per agent definition: its own system prompt and ONLY its own tools.
 * Each run is a brand-new conversation: system prompt + the task text. Nothing from the coordinator's history
 * comes along, which is the point (small, focused context) and the danger (the task must say everything).
 */
public class SubagentRunner {

    /** When and where one subagent ran: used to show that parallel spawns really overlap. */
    public record Run(String agent, boolean virtualThread, long startMs, long endMs) {
    }

    private final Map<String, AgentDefinition> definitions = new LinkedHashMap<>();
    private final Map<String, ChatClient> clients = new LinkedHashMap<>();
    private final List<Run> runs = Collections.synchronizedList(new ArrayList<>());
    private final long createdAt = System.nanoTime();
    private Duration simulatedLatency = Duration.ZERO;

    public SubagentRunner(ChatModel model, List<AgentDefinition> agents, InvestigationTools tools) {
        List<ToolCallback> toolbox = List.of(ToolCallbacks.from(tools));
        for (AgentDefinition agent : agents) {
            // Depth one: only the coordinator spawns. A subagent that could spawn could start a chain nobody sees.
            if (agent.canSpawn()) {
                throw new IllegalArgumentException(agent.name() + " lists " + AgentDefinition.SPAWN_TOOL
                        + ": only the coordinator may spawn subagents");
            }
            List<ToolCallback> own = new ArrayList<>();
            for (String toolName : agent.allowedTools()) {
                own.add(toolbox.stream().filter(t -> t.getToolDefinition().name().equals(toolName)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Unknown tool " + toolName)));
            }
            definitions.put(agent.name(), agent);
            clients.put(agent.name(), ChatClient.builder(model)
                    .defaultSystem(agent.systemPrompt())
                    .defaultToolCallbacks(own) // the model is never even told about the other tools
                    .build());
        }
    }

    /** SIMULATION: stands for network time per subagent run, so parallel vs one-by-one shows in wall-clock time. */
    public SubagentRunner simulatedLatency(Duration latency) {
        this.simulatedLatency = latency;
        return this;
    }

    /** Runs one subagent on its task. Problems come back as a handoff with a gap, so the coordinator can react. */
    public Handoff run(SpawnRequest request) {
        ChatClient client = clients.get(request.agent());
        if (client == null) {
            return new Handoff(request.agent(), "none", List.of(),
                    List.of("No agent named '" + request.agent() + "'. Known agents: " + clients.keySet()));
        }
        long start = millisSinceStart();
        sleep(simulatedLatency);
        // A fresh conversation: [system prompt, task]. ChatClient's ToolCallingAdvisor runs this agent's tool loop.
        String reply = client.prompt().user(request.task()).call().content();
        runs.add(new Run(request.agent(), Thread.currentThread().isVirtual(), start, millisSinceStart()));
        try {
            return Handoffs.parse(reply);
        }
        catch (RuntimeException e) {
            return new Handoff(request.agent(), "none", List.of(), List.of("Reply was not a valid handoff: " + reply));
        }
    }

    /** Several subagents at once, each on its own virtual thread (P8's ParallelRunner); results in request order. */
    public List<Handoff> runAll(List<SpawnRequest> requests) {
        List<Callable<Handoff>> tasks = new ArrayList<>();
        requests.forEach(r -> tasks.add(() -> run(r)));
        return ParallelRunner.sections(tasks);
    }

    public AgentDefinition definition(String agentName) {
        return definitions.get(agentName);
    }

    public List<Run> runs() {
        synchronized (runs) {
            return List.copyOf(runs);
        }
    }

    private long millisSinceStart() {
        return (System.nanoTime() - createdAt) / 1_000_000;
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted", e);
        }
    }
}
