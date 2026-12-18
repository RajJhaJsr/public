package com.learn.claimdesk.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;

/**
 * Fake tokenizer: about 4 characters per token, rounded up. Real tokenizers differ per model.
 * A real API reports exact usage in every response; an estimate like this is for checking a
 * budget BEFORE a call (P5).
 */
public final class Tokens {

    private Tokens() {
    }

    public static int estimate(String text) {
        return text == null ? 0 : (text.length() + 3) / 4;
    }

    /** Input = every message sent + the tool definitions. The whole history is billed on EVERY call. */
    public static int estimateInput(Prompt prompt) {
        int tokens = 0;
        for (Message message : prompt.getInstructions()) {
            tokens += estimate(message.getText());
            if (message instanceof AssistantMessage assistant) {
                for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                    tokens += estimate(call.name() + call.arguments());
                }
            }
            if (message instanceof ToolResponseMessage results) {
                for (ToolResponseMessage.ToolResponse result : results.getResponses()) {
                    tokens += estimate(result.name() + result.responseData());
                }
            }
        }
        // Tool names, descriptions and JSON schemas are sent with every request, so they cost input tokens too.
        if (prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolCallbacks() != null) {
            for (ToolCallback tool : options.getToolCallbacks()) {
                var definition = tool.getToolDefinition();
                tokens += estimate(definition.name() + definition.description() + definition.inputSchema());
            }
        }
        return Math.max(tokens, 1);
    }
}
