package com.learn.claimdesk.p02_loop;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;

/**
 * The agentic loop, written by hand on the low-level API (ChatModel + ToolCallingManager).
 * Read {@link #oneRoundTripByHand} first: one tool round trip with every step visible. Then
 * {@link #run}: the same step repeated until the model says it is finished.
 */
public class AgentLoop {

    /** Safety net only. Hitting it is a bug or a stuck model, so it throws; it is never the normal stop. */
    public static final int DEFAULT_MAX_MODEL_CALLS = 10;

    /** The answer, how many model calls it took, and the full history (we own it, like in P1). */
    public record Result(String answer, int modelCalls, List<Message> history) {
    }

    private final ChatModel chatModel;
    private final int maxModelCalls;
    // Runs the tools a reply asks for. Spring AI's default: finds each ToolCallback by name, runs it,
    // turns a tool's exception into a tool result, enforces call limits, records observations.
    private final ToolCallingManager toolCallingManager = ToolCallingManager.builder().build();

    public AgentLoop(ChatModel chatModel) {
        this(chatModel, DEFAULT_MAX_MODEL_CALLS);
    }

    public AgentLoop(ChatModel chatModel, int maxModelCalls) {
        this.chatModel = chatModel;
        this.maxModelCalls = maxModelCalls;
    }

    /** Stage 1: ONE tool round trip, no helpers, so you can see each piece. */
    public Result oneRoundTripByHand(List<Message> startMessages, List<ToolCallback> tools) {
        // 1. Send the messages AND the tool definitions (name, description, JSON schema) with the request.
        ToolCallingChatOptions options = ToolCallingChatOptions.builder().toolCallbacks(tools).build();
        List<Message> history = new ArrayList<>(startMessages);
        ChatResponse first = chatModel.call(new Prompt(history, options));
        AssistantMessage request = first.getResult().getOutput();

        // 2. The model cannot run anything. With stop reason tool_use it ASKS us to run tools.
        if (first.getResult().getMetadata().getFinishReasonCategory() != FinishReasonCategory.TOOL_CALL) {
            history.add(request);
            return new Result(request.getText(), 1, history);
        }

        // 3. WE run each requested tool: find it by name, pass the JSON arguments, get a JSON string back.
        List<ToolResponseMessage.ToolResponse> results = new ArrayList<>();
        for (AssistantMessage.ToolCall call : request.getToolCalls()) {
            ToolCallback tool = findTool(tools, call.name());
            String output = tool.call(call.arguments());
            // The result carries the call's id: that is how the model matches results to requests.
            results.add(new ToolResponseMessage.ToolResponse(call.id(), call.name(), output));
        }

        // 4. Append the assistant's tool-call message, then ONE message holding all the results.
        history.add(request);
        history.add(ToolResponseMessage.builder().responses(results).build());

        // 5. Call again. The model reads the results and answers (stop reason end_turn).
        ChatResponse second = chatModel.call(new Prompt(history, options));
        history.add(second.getResult().getOutput());
        return new Result(second.getResult().getOutput().getText(), 2, history);
    }

    /** Stages 2-4: call, run tools while the stop reason is tool_use, finish on end_turn. */
    public Result run(List<Message> startMessages, List<ToolCallback> tools) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder().toolCallbacks(tools).build();
        List<Message> history = new ArrayList<>(startMessages);

        for (int call = 1; call <= maxModelCalls; call++) {
            Prompt prompt = new Prompt(history, options); // the WHOLE history, every time
            ChatResponse response = chatModel.call(prompt);
            Generation result = response.getResult();
            AssistantMessage reply = result.getOutput();
            String stopReason = result.getMetadata().getFinishReason();

            // The stop reason decides, not the text. A tool_use reply may ALSO contain text.
            FinishReasonCategory category = result.getMetadata().getFinishReasonCategory();
            if (category == FinishReasonCategory.COMPLETED) {
                System.out.println("[loop] call " + call + ": " + stopReason + " -> finished");
                history.add(reply);
                return new Result(reply.getText(), call, history);
            }
            if (category != FinishReasonCategory.TOOL_CALL) {
                // max_tokens or refusal mid-task. P1 showed how to handle each; here we fail loudly.
                throw new IllegalStateException("Model stopped with '" + stopReason + "' on call " + call
                        + "; this loop only continues on tool_use");
            }

            System.out.println("[loop] call " + call + ": " + stopReason + " -> app runs "
                    + reply.getToolCalls().size() + " tool call(s)");
            // Runs EVERY requested call (also several in one reply). The new history is the old one
            // + the assistant's tool-call message + one ToolResponseMessage with all the results.
            ToolExecutionResult executed = toolCallingManager.executeToolCalls(prompt, response);
            history = new ArrayList<>(executed.conversationHistory());
        }
        throw new IllegalStateException("Agent did not finish within " + maxModelCalls
                + " model calls. The model may be stuck repeating a tool; check the trace.");
    }

    private static ToolCallback findTool(List<ToolCallback> tools, String name) {
        for (ToolCallback tool : tools) {
            if (tool.getToolDefinition().name().equals(name)) {
                return tool;
            }
        }
        throw new IllegalStateException("The model asked for unknown tool '" + name + "'");
    }
}
