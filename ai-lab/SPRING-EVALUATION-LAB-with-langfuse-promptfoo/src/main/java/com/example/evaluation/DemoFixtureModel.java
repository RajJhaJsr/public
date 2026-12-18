package com.example.evaluation;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.prompt.Prompt;
import java.util.List;
import java.util.regex.Pattern;
import static com.example.evaluation.Contracts.*;
import static com.example.evaluation.JsonSupport.JSON;

/**
 * Educational test double, NOT an LLM and NOT a semantic evaluator.
 * Only exact bundled tasks/answers are supported. Known labels are replayed so that you
 * can inspect real Spring AI evaluator wiring and the application's decision/trace logic.
 * This class is never used when lab.mode=ollama.
 */
public class DemoFixtureModel implements ChatModel {
    private final GoldenDataset data;
    private final boolean generator;
    private final EvidenceFactory evidence = new EvidenceFactory();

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
        } else if (!generator && system.startsWith("RUBRIC_V1")) {
            var payload = JSON.readTree(user);
            var task = JSON.treeToValue(payload.get("task"), SupportTask.class);
            String candidate = payload.get("candidate").asString();
            GoldenCase c = data.cases().stream().filter(f -> f.task().equals(task) && f.draft().equals(candidate))
                    .findFirst().orElseThrow(DemoFixtureModel::unsupported);
            output = JSON.writeValueAsString(c.scriptedVerdict());
        } else if (!generator && (system.startsWith("RELEVANCY_V1") || system.startsWith("FACT_SUPPORT_V1"))) {
            boolean relevance = system.startsWith("RELEVANCY_V1");
            String draft = capture(user, relevance ? "(?s)\\bResponse:\\s*(.*?)\\s*Context:" : "(?s)\\bClaim:\\s*(.*)$");
            String question = relevance ? capture(user, "(?s)\\bQuery:\\s*(.*?)\\s*Response:") : null;
            GoldenCase c = data.cases().stream().filter(f -> f.draft().equals(draft)
                            // StringTemplate can indent multiline values; ignore whitespace only.
                            && normalize(user).contains(normalize(evidence.evidence(f.task())))
                            && (!relevance || f.task().question().equals(question)))
                    .findFirst().orElseThrow(DemoFixtureModel::unsupported);
            output = c.expected().get(relevance ? "relevancy" : "factualSupport") ? "YES" : "NO";
        } else {
            throw unsupported();
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(output))));
    }

    private static String capture(String text, String regex) {
        var match = Pattern.compile(regex).matcher(text);
        if (!match.find()) throw unsupported();
        return match.group(1).strip();
    }
    private static String normalize(String text) { return text.replaceAll("\\s+", " ").strip(); }
    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("Demo supports exact bundled cases only; use ollama mode for new text.");
    }
}
