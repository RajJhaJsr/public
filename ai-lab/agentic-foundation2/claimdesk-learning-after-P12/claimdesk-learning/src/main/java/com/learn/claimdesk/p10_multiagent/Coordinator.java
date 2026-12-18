package com.learn.claimdesk.p10_multiagent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;

import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p08_workflows.ParallelRunner;
import com.learn.claimdesk.p10_multiagent.Handoffs.Handoff;
import com.learn.claimdesk.p10_multiagent.Handoffs.Investigation;
import com.learn.claimdesk.p10_multiagent.Handoffs.Round;
import com.learn.claimdesk.p10_multiagent.Handoffs.SpawnRequest;

/**
 * The hub. Its loop is P2's agentic loop by hand, with one difference: ALL tool calls in one reply run at the same
 * time. ChatClient's ToolCallingAdvisor runs them one after another, which is why this loop is hand-written.
 * Every task goes out from here and every handoff comes back here: one place to see, log and handle errors.
 */
public class Coordinator {

    /** Safety net only. The normal stop is the model's end_turn after a synthesis without gaps. */
    public static final int MAX_MODEL_CALLS = 10;

    private final ChatModel model;
    private final AgentDefinition definition = Agents.coordinator();
    private final List<ToolCallback> tools = new ArrayList<>();

    public Coordinator(ChatModel model, SubagentRunner runner, ClaimTools claimTools) {
        this.model = model;
        for (ToolCallback tool : ToolCallbacks.from(claimTools)) {
            if (definition.allowedTools().contains(tool.getToolDefinition().name())) {
                tools.add(tool); // get_claim only: the coordinator reads the case, the subagents dig
            }
        }
        // Spawning is a tool like any other: a name, a description the model reads, an input schema.
        // FunctionToolCallback builds the schema from the SpawnRequest record; the result (a Handoff) goes back as JSON.
        Function<SpawnRequest, Handoff> spawn = runner::run;
        tools.add(FunctionToolCallback.builder(AgentDefinition.SPAWN_TOOL, spawn)
                .description("Start a subagent on a task and get its handoff (findings with sources, and gaps). "
                        + "The subagent sees ONLY the task text. Several calls in one reply run in parallel.")
                .inputType(SpawnRequest.class)
                .build());
    }

    public List<ToolCallback> tools() {
        return tools;
    }

    public Investigation investigate(String question) {
        List<Message> history = new ArrayList<>(List.of(new SystemMessage(definition.systemPrompt()),
                new UserMessage(question)));
        ToolCallingChatOptions options = ToolCallingChatOptions.builder().toolCallbacks(tools).build();
        List<Round> rounds = new ArrayList<>();
        for (int call = 1; call <= MAX_MODEL_CALLS; call++) {
            ChatResponse response = model.call(new Prompt(history, options));
            AssistantMessage reply = response.getResult().getOutput();
            history.add(reply);
            // Stop on the stop reason, never on "the reply has text" (P2).
            if (!MockChatModel.TOOL_USE.equals(response.getResult().getMetadata().getFinishReason())) {
                return new Investigation(question, reply.getText(), rounds);
            }
            List<ToolResponse> results = runAllAtOnce(reply.getToolCalls());
            history.add(ToolResponseMessage.builder().responses(results).build());
            recordRound(rounds, reply.getToolCalls(), results);
        }
        throw new IllegalStateException("Coordinator did not finish within " + MAX_MODEL_CALLS + " model calls");
    }

    /** Hub-and-spoke: the coordinator code runs every requested tool; spawns overlap on virtual threads. */
    private List<ToolResponse> runAllAtOnce(List<AssistantMessage.ToolCall> calls) {
        List<Callable<ToolResponse>> tasks = new ArrayList<>();
        for (AssistantMessage.ToolCall call : calls) {
            tasks.add(() -> new ToolResponse(call.id(), call.name(), execute(call)));
        }
        return ParallelRunner.sections(tasks);
    }

    private String execute(AssistantMessage.ToolCall call) {
        for (ToolCallback tool : tools) {
            if (tool.getToolDefinition().name().equals(call.name())) {
                try {
                    return tool.call(call.arguments());
                }
                catch (RuntimeException e) {
                    return "ERROR: " + e.getMessage(); // a failed tool is a result the model can react to (P2)
                }
            }
        }
        return "ERROR: unknown tool " + call.name();
    }

    private static void recordRound(List<Round> rounds, List<AssistantMessage.ToolCall> calls, List<ToolResponse> results) {
        List<SpawnRequest> spawns = new ArrayList<>();
        List<Handoff> handoffs = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            if (calls.get(i).name().equals(AgentDefinition.SPAWN_TOOL)) {
                spawns.add(Handoffs.JSON.readValue(calls.get(i).arguments(), SpawnRequest.class));
                String data = results.get(i).responseData();
                handoffs.add(data.startsWith("ERROR") ? new Handoff("?", "none", List.of(), List.of(data)) : Handoffs.parse(data));
            }
        }
        if (!spawns.isEmpty()) {
            rounds.add(new Round(rounds.size() + 1, spawns, handoffs));
        }
    }
}
