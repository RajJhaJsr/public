package com.example.bankguard;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/**
 * User-controlled tool loop: protocol determines completion, budgets determine aborts.
 */
public final class ManualAgent {
    private final ChatModel model;
    private final ToolCallingManager manager;

    public ManualAgent(ChatModel model, ToolCallingManager manager) {
        this.model = model;
        this.manager = manager;
    }

    public enum Status {COMPLETED, RETURN_DIRECT, BUDGET_EXCEEDED, INCOMPLETE, INVALID_RESPONSE, TOOL_REJECTED, FAILED}

    public record Budget(int maxModelCalls, int maxToolCalls, Duration timeout) {
        public Budget {
            if (maxModelCalls < 1 || maxToolCalls < 0 || timeout.isZero() || timeout.isNegative())
                throw new IllegalArgumentException("Invalid budget");
        }

        public static Budget defaults() {
            return new Budget(8, 12, Duration.ofSeconds(10000));
        }
    }

    public record Outcome(Status status, String detail, int modelCalls, int toolCalls, List<Message> history) {
    }

    public Outcome run(Prompt prompt, Budget budget) {
        int modelCalls = 0, toolCalls = 0;
        long start = System.nanoTime();
        Set<String> seenIds = new HashSet<>();
        Set<String> allowed = new HashSet<>();
        if (prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolCallbacks() != null)
            options.getToolCallbacks().forEach(c -> allowed.add(c.getToolDefinition().name()));
        while (true) {
            if (modelCalls >= budget.maxModelCalls() || expired(start, budget))
                return out(Status.BUDGET_EXCEEDED, "Model-call or time budget exhausted", modelCalls, toolCalls, prompt);
            try {
                modelCalls++;
                ChatResponse response = model.call(prompt);
                if (expired(start, budget))
                    return out(Status.BUDGET_EXCEEDED, "Time budget exhausted", modelCalls, toolCalls, prompt);
                if (response.getResults().size() != 1)
                    return out(Status.INVALID_RESPONSE, "Expected one generation", modelCalls, toolCalls, prompt);
                var generation = response.getResult();
                var category = generation.getMetadata().getFinishReasonCategory();
                var calls = generation.getOutput().getToolCalls();
                if (!response.hasToolCalls()) {
                    var history = new java.util.ArrayList<>(prompt.getInstructions());
                    history.add(generation.getOutput());
                    Status status = category == FinishReasonCategory.COMPLETED ? Status.COMPLETED : Status.INCOMPLETE;
                    return new Outcome(status, generation.getOutput().getText(), modelCalls, toolCalls, List.copyOf(history));
                }
                if (category != FinishReasonCategory.TOOL_CALL)
                    return out(Status.INVALID_RESPONSE, "Tool calls with inconsistent finish reason", modelCalls, toolCalls, prompt);
                if (toolCalls + calls.size() > budget.maxToolCalls())
                    return out(Status.BUDGET_EXCEEDED, "Tool-call budget exhausted before executing batch", modelCalls, toolCalls, prompt);
                for (var call : calls) {
                    if (!allowed.contains(call.name()) || call.id() == null || call.id().isBlank() || !seenIds.add(call.id()))
                        return out(Status.TOOL_REJECTED, "Unregistered tool or missing/duplicate call ID: " + call.name(), modelCalls, toolCalls, prompt);
                }
                toolCalls += calls.size(); // admitted attempts, not necessarily successful executions
                ToolExecutionResult result = manager.executeToolCalls(prompt, response);
                prompt = new Prompt(result.conversationHistory(), prompt.getOptions());
                if (expired(start, budget))
                    return out(Status.BUDGET_EXCEEDED, "Time budget exhausted after tool execution", modelCalls, toolCalls, prompt);
                if (result.returnDirect())
                    return out(Status.RETURN_DIRECT, "Tool requested direct return; inspect history", modelCalls, toolCalls, prompt);
            } catch (RuntimeException ex) {
                return out(Status.FAILED, ex.getClass().getSimpleName() + ": " + ex.getMessage(), modelCalls, toolCalls, prompt);
            }
        }
    }

    private static boolean expired(long start, Budget b) {
        return System.nanoTime() - start >= b.timeout().toNanos();
    }

    private static Outcome out(Status status, String detail, int model, int tools, Prompt prompt) {
        return new Outcome(status, detail, model, tools, List.copyOf(prompt.getInstructions()));
    }
}
