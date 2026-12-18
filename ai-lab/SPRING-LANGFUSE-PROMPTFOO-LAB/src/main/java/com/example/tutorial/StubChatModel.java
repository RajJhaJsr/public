package com.example.tutorial;

import java.util.List;
import java.util.Locale;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** Plays the role of a model by returning predictable text for the tutorial's two cases. */
@Component
public class StubChatModel implements ChatModel {
    @Override
    public ChatResponse call(Prompt prompt) {
        String instruction = prompt.getSystemMessage().getText().toLowerCase(Locale.ROOT);
        String question = prompt.getUserMessage().getText().toLowerCase(Locale.ROOT);
        String answer = "Your order is in transit.";
        if (instruction.contains("include refund status") && question.contains("refund")) {
            answer += " No refund request is recorded.";
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(answer))));
    }
}
