package com.example.evaluation;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import java.util.List;
import static com.example.evaluation.Contracts.*;
import static com.example.evaluation.JsonSupport.JSON;

/**
 * Educational test double, NOT an LLM and NOT a semantic evaluator.
 * Only exact bundled tasks/answers are supported. Known labels are replayed so that you
 * can inspect the Spring AI ChatClient rubric wiring and the application's decision/trace logic.
 * This class is never used when lab.mode=ollama.
 */
public class DemoFixtureModel implements ChatModel {
    private final GoldenDataset data;
    private final boolean generator;

    public DemoFixtureModel(GoldenDataset data, boolean generator) {
        this.data = data;
        this.generator = generator;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        String system = prompt.getSystemMessage().getText();
        String user = prompt.getUserMessage().getText();
        String output;
        if (generator && system.startsWith("GENERATOR_V1")) {
            var task = JSON.treeToValue(JSON.readTree(user).get("task"), SupportTask.class);
            output = data.cases().stream().filter(c -> c.task().equals(task)
                            && c.expected().values().stream().allMatch(Boolean::booleanValue))
                    .findFirst().orElseThrow(DemoFixtureModel::unsupported).draft();
        } else if (!generator && system.startsWith("RUBRIC_V2")) {
            var payload = JSON.readTree(user);
            var task = JSON.treeToValue(payload.get("task"), SupportTask.class);
            String candidate = payload.get("candidate").asString();
            GoldenCase c = data.cases().stream().filter(f -> f.task().equals(task) && f.draft().equals(candidate))
                    .findFirst().orElseThrow(DemoFixtureModel::unsupported);
            output = JSON.writeValueAsString(c.scriptedVerdict());
        } else {
            throw unsupported();
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(output))));
    }

    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Demo supports exact bundled cases only; use ollama mode for new text.");
    }
}
