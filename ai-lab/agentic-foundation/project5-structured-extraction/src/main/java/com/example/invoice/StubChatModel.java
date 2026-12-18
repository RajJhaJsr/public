package com.example.invoice;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

/**
 * A deterministic fake provider, NOT an LLM. Each scenario supplies a response function.
 * Real Spring AI Prompt/ChatResponse/AssistantMessage objects cross this boundary.
 * The trace is per run; do not share this mutable teaching stub across requests.
 */
public final class StubChatModel implements ChatModel {
    private final Function<Prompt, ChatResponse> script;
    private final List<Prompt> prompts = new ArrayList<>();
    private final List<ChatResponse> responses = new ArrayList<>();

    public StubChatModel(Function<Prompt, ChatResponse> script) {
        this.script = script;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        prompts.add(prompt);
        ChatResponse response = script.apply(prompt);
        responses.add(response);
        return response;
    }

    @Override
    public ChatOptions getOptions() {
        return org.springframework.ai.anthropic.AnthropicChatOptions.builder().build();
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.defer(() -> Flux.just(call(prompt))); // one whole response; not token streaming
    }

    public List<Prompt> prompts() {
        return List.copyOf(prompts);
    }

    public List<ChatResponse> responses() {
        return List.copyOf(responses);
    }

    public static ChatResponse answer(String text) {
        return finish(text, "end_turn", FinishReasonCategory.COMPLETED);
    }

    public static ChatResponse finish(String text, String reason, FinishReasonCategory category) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(text).build(),
                ChatGenerationMetadata.builder().finishReason(reason).finishReasonCategory(category).build())));
    }

    public static ChatResponse tools(String text, AssistantMessage.ToolCall... calls) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(text)
                .toolCalls(List.of(calls)).build(), ChatGenerationMetadata.builder()
                .finishReason("tool_use").finishReasonCategory(FinishReasonCategory.TOOL_CALL).build())));
    }

    public static AssistantMessage.ToolCall tool(String id, String name, String args) {
        return new AssistantMessage.ToolCall(id, "function", name, args);
    }

    public static List<ToolResponseMessage.ToolResponse> results(Prompt prompt) {
        return prompt.getInstructions().stream().filter(ToolResponseMessage.class::isInstance)
                .map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream()).toList();
    }

    public static List<String> toolNames(Prompt prompt) {
        if (prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolCallbacks() != null)
            return options.getToolCallbacks().stream().map(t -> t.getToolDefinition().name()).toList();
        return List.of();
    }

    /**
     * Check that both assistant request and matching tool result are present in history.
     */
    public static String result(Prompt prompt, String id, String name) {
        boolean requestPresent = prompt.getInstructions().stream().filter(AssistantMessage.class::isInstance)
                .map(AssistantMessage.class::cast).flatMap(m -> m.getToolCalls().stream())
                .anyMatch(c -> c.id().equals(id) && c.name().equals(name));
        if (!requestPresent) throw new IllegalStateException("Missing assistant tool request: " + id);
        return results(prompt).stream().filter(r -> r.id().equals(id) && r.name().equals(name))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing matching tool response: " + id)).responseData();
    }

    public void printTrace() {
        for (int i = 0; i < responses.size(); i++) {
            Prompt p = prompts.get(i);
            ChatResponse r = responses.get(i);
            System.out.printf("%nMODEL TURN %d | tools=%s%n", i + 1, toolNames(p));
            for (Message m : p.getInstructions()) {
                System.out.println("  " + m.getMessageType() + ": " + (m instanceof ToolResponseMessage ? "" : m.getText()));
                if (m instanceof AssistantMessage a)
                    a.getToolCalls().forEach(c -> System.out.println("    request " + c));
                if (m instanceof ToolResponseMessage t)
                    t.getResponses().forEach(x -> System.out.println("    result " + x));
            }
            System.out.println("  finish=" + r.getResult().getMetadata().getFinishReason());
            System.out.println("  output=" + r.getResult().getOutput().getText());
            r.getResult().getOutput().getToolCalls().forEach(c -> System.out.println("  requested " + c));
        }
    }
}
