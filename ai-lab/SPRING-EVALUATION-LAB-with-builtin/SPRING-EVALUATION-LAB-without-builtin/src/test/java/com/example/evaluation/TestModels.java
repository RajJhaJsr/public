package com.example.evaluation;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import java.util.ArrayList;
import java.util.List;

final class TestModels {
    private TestModels() {}
    static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
    static class Recording implements ChatModel {
        final List<Prompt> prompts = new ArrayList<>();
        final String output;
        Recording(String output) { this.output = output; }
        @Override public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return response(output);
        }
    }
    static LabProperties demoProperties() {
        return new LabProperties("demo", new LabProperties.ModelSettings("http://localhost:11434", "generator-test"),
                new LabProperties.ModelSettings("http://localhost:11434", "judge-test"), 1, 2);
    }
}
