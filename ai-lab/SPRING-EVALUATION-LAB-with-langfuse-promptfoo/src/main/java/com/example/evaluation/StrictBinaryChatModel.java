package com.example.evaluation;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.ChatOptions;

/**
 * The built-ins return a boolean, but malformed model text must be a protocol ERROR,
 * not an ordinary negative judgment. This narrow decorator validates their YES/NO protocol.
 */
public class StrictBinaryChatModel implements ChatModel {
    private final ChatModel delegate;
    public StrictBinaryChatModel(ChatModel delegate) { this.delegate = delegate; }

    // Preserve provider options (including the model name) when ChatClient wraps this model.
    @Override public ChatOptions getOptions() { return delegate.getOptions(); }

    @Override
    public ChatResponse call(Prompt prompt) {
        ChatResponse response = delegate.call(prompt);
        if (response == null || response.getResults().size() != 1 || response.hasToolCalls()) {
            throw new IllegalStateException("Expected one plain-text binary verdict");
        }
        String text = response.getResult().getOutput().getText();
        if (text == null || !(text.strip().equalsIgnoreCase("yes") || text.strip().equalsIgnoreCase("no"))) {
            throw new IllegalStateException("Expected exactly YES or NO");
        }
        return response;
    }
}
