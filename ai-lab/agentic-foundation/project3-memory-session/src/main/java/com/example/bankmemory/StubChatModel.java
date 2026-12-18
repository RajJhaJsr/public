package com.example.bankmemory;

import java.util.*;
import java.util.function.Function;

import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import reactor.core.publisher.Flux;

/**
 * Stateless deterministic provider. Trace exists only for assertions, never for reasoning.
 */
public final class StubChatModel implements ChatModel {
    private final Function<Prompt, String> script;
    private final boolean toolMode;
    private final List<Prompt> trace = new ArrayList<>();

    public StubChatModel(Function<Prompt, String> script) {
        this(script, false);
    }

    private StubChatModel(Function<Prompt, String> script, boolean toolMode) {
        this.script = script;
        this.toolMode = toolMode;
    }

    public static StubChatModel orderTool() {
        return new StubChatModel(p -> "Order lookup complete.", true);
    }

    public static StubChatModel banking() {
        return new StubChatModel(p -> {
            String latest = p.getInstructions().stream().filter(UserMessage.class::isInstance).map(Message::getText).reduce((a, b) -> b).orElse("");
            String context = plain(p);
            if (latest.startsWith("Remember "))
                return "Acknowledged.";
            if (latest.contains("reference"))
                return context.contains("ORD-100") ? "Reference ORD-100" : "Reference UNKNOWN";
            if (latest.contains("case facts"))
                return context.contains("1250.75") ? "Exact amount INR 1250.75" : "Amount UNKNOWN";
            return "Acknowledged: " + latest;
        });
    }

    public static String plain(Prompt p) {
        return p.getInstructions().stream().map(m -> Objects.toString(m.getText(), "")).reduce("", (a, b) -> a + "\n" + b);
    }

    @Override
    public ChatResponse call(Prompt p) {
        trace.add(p);
        if (toolMode) {
            var result = p.getInstructions().stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream()).filter(r -> r.id().equals("order-call-1")).findFirst();
            if (result.isEmpty())
                return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(new AssistantMessage.ToolCall("order-call-1", "function", "lookup_order", "{\"orderId\":\"ORD-100\"}"))).build(), ChatGenerationMetadata.builder().finishReason("tool_use").finishReasonCategory(FinishReasonCategory.TOOL_CALL).build())));
            String json = result.orElseThrow().responseData();
            if (json.contains("irrelevant_") || !json.contains("1250.75"))
                throw new IllegalStateException("Unexpected tool data");
        }
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(script.apply(p)).build(), ChatGenerationMetadata.builder().finishReason("end_turn").finishReasonCategory(FinishReasonCategory.COMPLETED).build())));
    }

    @Override
    public ChatOptions getOptions() {
        return org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build();
    }

    @Override
    public Flux<ChatResponse> stream(Prompt p) {
        return Flux.defer(() -> Flux.just(call(p)));
    }

    public List<Prompt> prompts() {
        return List.copyOf(trace);
    }

    public Prompt last() {
        return trace.getLast();
    }
}
