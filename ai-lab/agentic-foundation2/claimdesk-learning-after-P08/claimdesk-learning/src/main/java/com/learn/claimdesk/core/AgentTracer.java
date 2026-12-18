package com.learn.claimdesk.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Prints every model call as a readable block and keeps per-call numbers for tests.
 * MockChatModel calls {@link #modelCall} after each call, so the trace shows exactly what the
 * "API" received: all messages, the options, the stop reason, tool calls, tokens and cost.
 */
public class AgentTracer {

    /** One model call, as numbers you can assert on. */
    public record Call(int number, int messagesSent, String stopReason, int inputTokens, int outputTokens,
            double cost, String rule) {
    }

    private static final int OLDER_LIMIT = 110;  // characters shown per older message
    private static final int NEWEST_LIMIT = 600; // the newest message is shown (almost) whole

    private final List<Call> calls = new ArrayList<>();
    private final boolean printEachCall;

    public AgentTracer() {
        this(true);
    }

    /**
     * @param printEachCall false = only count calls, tokens and cost (added in P8: a workflow over many claims
     *                      makes dozens of calls, and a summary table reads better than dozens of blocks)
     */
    public AgentTracer(boolean printEachCall) {
        this.printEachCall = printEachCall;
    }

    // synchronized (P8): parallel workflow steps report here at the same time; this keeps the list
    // consistent and prints each call as one unbroken block.
    public synchronized void modelCall(Prompt prompt, ChatResponse response) {
        Generation result = response.getResult();
        Usage usage = response.getMetadata().getUsage();
        String model = response.getMetadata().getModel();
        String stopReason = result.getMetadata().getFinishReason();
        double cost = CostCalculator.cost(model, usage);
        String rule = response.getMetadata().getOrDefault(MockChatModel.RULE_KEY, "?");
        Call call = new Call(calls.size() + 1, prompt.getInstructions().size(), stopReason,
                usage.getPromptTokens(), usage.getCompletionTokens(), cost, rule);
        calls.add(call);
        if (printEachCall) {
            print(call, model, prompt, result);
        }
    }

    public synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    public synchronized Call lastCall() {
        return calls.get(calls.size() - 1);
    }

    public synchronized long totalInputTokens() {
        return calls.stream().mapToLong(Call::inputTokens).sum();
    }

    public synchronized long totalOutputTokens() {
        return calls.stream().mapToLong(Call::outputTokens).sum();
    }

    public synchronized double totalCost() {
        return calls.stream().mapToDouble(Call::cost).sum();
    }

    public void printTotals() {
        System.out.printf(Locale.ROOT, "TOTAL  %d model calls | tokens in=%d out=%d | cost=$%.6f%n",
                calls.size(), totalInputTokens(), totalOutputTokens(), totalCost());
    }

    private void print(Call call, String model, Prompt prompt, Generation result) {
        System.out.println("+-- model call #" + call.number() + " " + "-".repeat(40) + " " + model);
        // The API is stateless: these messages are EVERYTHING the model sees on this call.
        System.out.println("| messages sent: " + call.messagesSent());
        List<Message> messages = prompt.getInstructions();
        for (int i = 0; i < messages.size(); i++) {
            // The newest message is what changed since the last call (in a tool loop: the tool result
            // that just came back), so it is shown at full length; older ones are shortened.
            printMessage(messages.get(i), i == messages.size() - 1 ? NEWEST_LIMIT : OLDER_LIMIT);
        }
        ChatOptions options = prompt.getOptions();
        if (options != null) {
            System.out.println("| options: maxTokens=" + options.getMaxTokens() + " temperature="
                    + options.getTemperature() + " stopSequences="
                    + String.valueOf(options.getStopSequences()).replace("\n", "\\n"));
        }
        System.out.println("| reply: stop_reason=" + call.stopReason() + " ("
                + result.getMetadata().getFinishReasonCategory() + ")  rule=\"" + call.rule() + "\"");
        printMessage(result.getOutput(), OLDER_LIMIT);
        System.out.printf(Locale.ROOT, "| tokens: in=%d out=%d  cost=$%.6f%n", call.inputTokens(),
                call.outputTokens(), call.cost());
        System.out.println("+" + "-".repeat(70));
    }

    private static void printMessage(Message message, int limit) {
        String text = message.getText();
        if (message instanceof ToolResponseMessage results) {
            for (ToolResponseMessage.ToolResponse r : results.getResponses()) {
                System.out.println("|   [TOOL_RESULT] " + r.name() + " -> " + oneLine(r.responseData(), limit));
            }
            return;
        }
        if (text != null && !text.isEmpty()) {
            System.out.println("|   [" + message.getMessageType() + "] " + oneLine(text, limit));
        }
        if (message instanceof AssistantMessage assistant) {
            for (AssistantMessage.ToolCall call : assistant.getToolCalls()) {
                System.out.println("|   [TOOL_CALL] " + call.name() + " " + call.arguments() + "  id=" + call.id());
            }
        }
    }

    /** Messages can be long and multi-line: show one line, max 110 chars. */
    static String oneLine(String text) {
        return oneLine(text, OLDER_LIMIT);
    }

    static String oneLine(String text, int limit) {
        String flat = text == null ? "" : text.replace("\r", "").replace("\n", " / ");
        return flat.length() <= limit ? flat : flat.substring(0, limit - 3) + "...";
    }
}
