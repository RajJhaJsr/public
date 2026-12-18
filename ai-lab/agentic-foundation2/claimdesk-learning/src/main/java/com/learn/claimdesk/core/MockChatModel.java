package com.learn.claimdesk.core;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/**
 * A deterministic, rule-based stand-in for a real LLM, implementing Spring AI's {@link ChatModel}.
 * The first rule whose condition matches the Prompt wins. Replies look like what a Claude model
 * returns through Spring AI: an AssistantMessage (text and/or tool calls), an Anthropic-style
 * stop reason, and token usage (about chars / 4, see {@link Tokens}).
 */
public class MockChatModel implements ChatModel {

    // Anthropic stop_reason values. Spring AI maps them to a portable FinishReasonCategory:
    // end_turn/stop_sequence -> COMPLETED, tool_use -> TOOL_CALL, max_tokens -> TRUNCATED, refusal -> FILTERED.
    public static final String END_TURN = "end_turn";
    public static final String TOOL_USE = "tool_use";
    public static final String MAX_TOKENS = "max_tokens";
    public static final String STOP_SEQUENCE = "stop_sequence";
    public static final String REFUSAL = "refusal";

    public static final String DEFAULT_MODEL = "mock-sonnet";
    /** Response metadata key holding the name of the rule that produced the reply. */
    public static final String RULE_KEY = "mock.rule";

    private final String scriptName;
    private final List<MockRule> rules;
    private final AgentTracer tracer; // optional
    private int idCounter; // only used to make ids; replies never depend on it (guarded by nextId)
    // volatile + synchronized nextId (P8): workflows call the same model from several threads at once.
    private volatile Prompt lastPrompt;

    public MockChatModel(String scriptName, List<MockRule> rules) {
        this(scriptName, rules, null);
    }

    public MockChatModel(String scriptName, List<MockRule> rules, AgentTracer tracer) {
        this.scriptName = scriptName;
        this.rules = List.copyOf(rules);
        this.tracer = tracer;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        if (prompt.getInstructions().isEmpty()) {
            throw new IllegalArgumentException("A prompt needs at least one message");
        }
        this.lastPrompt = prompt;
        MockRule rule = firstMatchingRule(prompt);
        ChatOptions options = prompt.getOptions() != null ? prompt.getOptions() : getOptions();
        ChatResponse response = buildResponse(prompt, rule, options);
        if (tracer != null) {
            tracer.modelCall(prompt, response);
        }
        return response;
    }

    /**
     * The defaults ChatClient starts from. They must be ToolCallingChatOptions: ChatClient always
     * adds a ToolCallingAdvisor, and that advisor only runs the tool loop for this options type.
     */
    @Override
    public ChatOptions getOptions() {
        return ToolCallingChatOptions.builder().model(DEFAULT_MODEL).maxTokens(1024).build();
    }

    /** The last Prompt this model received: exactly what a real API would have been sent. */
    public Prompt lastPrompt() {
        return lastPrompt;
    }

    private MockRule firstMatchingRule(Prompt prompt) {
        for (MockRule rule : rules) {
            if (rule.matches(prompt)) {
                return rule;
            }
        }
        Message newest = MockRule.newest(prompt);
        StringBuilder help = new StringBuilder("No rule in " + scriptName + " matched.\n")
                .append("  Newest message (").append(newest.getMessageType()).append("): '")
                .append(describe(newest)).append("'\n  Rules tried, in order:\n");
        rules.forEach(rule -> help.append("    - ").append(rule).append('\n'));
        throw new IllegalStateException(help.toString());
    }

    /** Tool results have no text of their own (getText() is ""), so show each tool's name and data. */
    private static String describe(Message message) {
        if (message instanceof ToolResponseMessage results) {
            List<String> parts = new ArrayList<>();
            results.getResponses().forEach(r -> parts.add(r.name() + " -> " + r.responseData()));
            return String.join(" | ", parts);
        }
        return message.getText();
    }

    private ChatResponse buildResponse(Prompt prompt, MockRule rule, ChatOptions options) {
        MockRule.Reply reply = rule.reply(prompt);
        String text = reply.text();
        String stopReason = reply.stopReason();
        // P7: tool_choice. With "any" or a named tool the API makes the reply a tool call, with no text before it.
        ToolChoice choice = ToolChoice.of(prompt);
        choice.enforce(rule.name(), reply.toolCalls());
        if (choice.mode() == ToolChoice.Mode.ANY || choice.mode() == ToolChoice.Mode.TOOL) {
            text = null;
        }
        List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        for (MockRule.ToolCallSpec call : reply.toolCalls()) {
            toolCalls.add(new AssistantMessage.ToolCall(nextId("toolu_mock_"), "function", call.name(),
                    call.argumentsJson()));
        }

        // Stop sequence: generation stops BEFORE the earliest sequence; the sequence is not returned.
        int cut = earliestStopSequence(text, options.getStopSequences());
        if (cut >= 0) {
            text = text.substring(0, cut);
            stopReason = STOP_SEQUENCE;
            toolCalls.clear(); // generation ended before any tool call was written
        }

        // max_tokens is a hard cap on OUTPUT. A real model is cut off mid-sentence, and so are we.
        Integer maxTokens = options.getMaxTokens();
        if (maxTokens != null && Tokens.estimate(text) > maxTokens) {
            text = text.substring(0, maxTokens * 4);
            stopReason = MAX_TOKENS;
            toolCalls.clear();
        }

        AssistantMessage message = AssistantMessage.builder().content(text).toolCalls(toolCalls).build();
        int outputTokens = Tokens.estimate(text);
        for (AssistantMessage.ToolCall call : toolCalls) {
            outputTokens += Tokens.estimate(call.name() + call.arguments());
        }
        String model = options.getModel() != null ? options.getModel() : DEFAULT_MODEL;
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .id(nextId("msg_mock_"))
                .model(model)
                .usage(new DefaultUsage(Tokens.estimateInput(prompt), Math.max(outputTokens, 1)))
                .keyValue(RULE_KEY, rule.name())
                .build();
        Generation generation = new Generation(message,
                ChatGenerationMetadata.builder().finishReason(stopReason).build());
        return new ChatResponse(List.of(generation), metadata);
    }

    private static int earliestStopSequence(String text, List<String> stopSequences) {
        if (text == null || stopSequences == null) {
            return -1;
        }
        int earliest = -1;
        for (String stop : stopSequences) {
            int at = text.indexOf(stop);
            if (at >= 0 && (earliest < 0 || at < earliest)) {
                earliest = at;
            }
        }
        return earliest;
    }

    private synchronized String nextId(String prefix) {
        idCounter++;
        return prefix + String.format("%04d", idCounter);
    }
}
