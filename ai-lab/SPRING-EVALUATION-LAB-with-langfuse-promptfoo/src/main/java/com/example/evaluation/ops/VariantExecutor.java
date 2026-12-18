package com.example.evaluation.ops;

import com.example.evaluation.*;
import com.example.evaluation.Contracts.*;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.Map;
import static com.example.evaluation.JsonSupport.JSON;
import static com.example.evaluation.ops.OpsContracts.*;

@Component
public class VariantExecutor {
    private final LabProperties lab;
    private final GoldenDataset golden;
    private final EvidenceFactory evidence;
    private final LabTelemetry telemetry;
    public VariantExecutor(LabProperties lab, GoldenDataset golden, EvidenceFactory evidence, LabTelemetry telemetry) {
        this.lab = lab; this.golden = golden; this.evidence = evidence; this.telemetry = telemetry;
    }
    public String generate(SupportTask task, Variant variant, PromptSnapshot prompt) {
        ChatModel model;
        String modelName;
        if (lab.demo()) {
            modelName = "scripted-generator";
            model = ignored -> {
                String draft = golden.cases().stream().filter(c -> c.task().equals(task)
                        && c.expected().values().stream().allMatch(Boolean::booleanValue)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Scripted mode supports bundled tasks only")).draft();
                return new ChatResponse(List.of(new Generation(new AssistantMessage(draft))));
            };
        } else {
            modelName = variant.model() == null ? lab.generator().model() : variant.model();
            model = ModelConfiguration.ollama(new LabProperties.ModelSettings(lab.generator().baseUrl(), modelName), lab.readTimeoutSeconds(), 320);
        }
        var payload = Map.of("task", task, "evidence", evidence.evidence(task), "requirements", evidence.completeness(task));
        var request = new Prompt(List.of(new SystemMessage(prompt.text()), new UserMessage(JSON.writeValueAsString(payload))));
        var response = telemetry.modelCall(model, request, "generator", modelName, prompt);
        if (response.getResult() == null || response.getResult().getOutput().getText() == null)
            throw new IllegalStateException("Generator returned no reply");
        String draft = response.getResult().getOutput().getText();
        return telemetry.step("code." + variant.agentVersion(), "span", () -> transform(draft, variant.agentVersion(), task));
    }
    /** A deliberately broken, selectable implementation makes CI failures reproducible without an LLM. */
    static String transform(String draft, String version, SupportTask task) {
        return switch (version) {
            case "reply-v1" -> draft;
            case "reply-v2" -> draft.strip().replace("\r\n", "\n");
            // Simulate a legacy formatter bug in replies that include a delivery date.
            case "omit-refund-v0" -> task.order().estimatedDelivery() == null ? draft
                    : draft.replace("No refund request is recorded. ", "");
            default -> throw new IllegalArgumentException("Unknown implementation");
        };
    }
}
