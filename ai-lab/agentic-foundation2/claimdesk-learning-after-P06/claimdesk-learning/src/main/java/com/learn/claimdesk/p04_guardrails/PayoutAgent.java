package com.learn.claimdesk.p04_guardrails;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;

/**
 * The P2 agent loop plus one new exit: PENDING_APPROVAL.
 * <pre>
 *   call model -> tool_use -> ToolCallingManager.executeToolCalls(...)
 *                               |-- runs the tools (through ToolGuard)       -> loop again
 *                               '-- throws ToolCallConfirmationRequiredException
 *                                   (PayoutPolicy says a person must decide; NOTHING ran)
 *                                   -> save the run in ApprovalStore, return PENDING_APPROVAL
 *   ... hours later, an adjuster decides ...
 *   resume(runId) -> executeToolCalls(savedPrompt, savedReply, decisions) -> loop again
 * </pre>
 * The pause, the exception and ToolCallDecisions are Spring AI 2.1's own human-in-the-loop API.
 */
public class PayoutAgent {

    public static final int MAX_MODEL_CALLS = 12; // safety net, never the normal stop (P2)
    public static final String PENDING_MESSAGE = "Your payment needs an adjuster's approval. We'll let you know "
            + "as soon as they've decided, usually within one working day.";

    public enum Status {
        DONE, PENDING_APPROVAL
    }

    public record Result(Status status, String answer, String runId, List<Message> history) {
    }

    private final ChatModel model;
    private final ApprovalStore approvals;
    private final ToolCallingManager toolCallingManager;

    public PayoutAgent(ChatModel model, PayoutPolicy policy, ApprovalStore approvals) {
        this.model = model;
        this.approvals = approvals;
        // The default manager, plus a confirmation policy: which calls must wait for a person.
        this.toolCallingManager = ToolCallingManager.builder()
                .toolCallConfirmationPolicy(policy.confirmationPolicy())
                .build();
    }

    public Result run(String runId, List<Message> startMessages, List<ToolCallback> tools) {
        return loop(runId, new ArrayList<>(startMessages), tools);
    }

    /** Continues a paused run from the store. Any PayoutAgent instance can do it: the state is in the store. */
    public Result resume(String runId) {
        ApprovalStore.PendingRun run = approvals.get(runId);
        ToolCallDecisions decisions = approvals.decisionsFor(runId); // fails if nobody has decided yet
        System.out.println("[agent] resuming " + runId + " (" + run.state() + " by " + run.decidedBy() + ")");
        // Runs the SAVED reply's tool calls with the decisions: allowed calls run, denied ones answer
        // the model with the denial message. Then the loop carries on as if it had never stopped.
        ToolExecutionResult executed = toolCallingManager.executeToolCalls(run.prompt(), run.reply(), decisions);
        return loop(runId, new ArrayList<>(executed.conversationHistory()), run.tools());
    }

    private Result loop(String runId, List<Message> history, List<ToolCallback> tools) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder().toolCallbacks(tools).build();
        for (int call = 1; call <= MAX_MODEL_CALLS; call++) {
            Prompt prompt = new Prompt(history, options);
            ChatResponse response = model.call(prompt);
            AssistantMessage reply = response.getResult().getOutput();
            FinishReasonCategory category = response.getResult().getMetadata().getFinishReasonCategory();
            if (category == FinishReasonCategory.COMPLETED) {
                history.add(reply);
                return new Result(Status.DONE, reply.getText(), runId, history);
            }
            if (category != FinishReasonCategory.TOOL_CALL) {
                throw new IllegalStateException("Model stopped with " + response.getResult().getMetadata().getFinishReason());
            }
            try {
                ToolExecutionResult executed = toolCallingManager.executeToolCalls(prompt, response);
                history = new ArrayList<>(executed.conversationHistory());
            }
            catch (ToolCallConfirmationRequiredException pause) {
                System.out.println("[agent] PAUSED: tool calls " + pause.getToolCallIds() + " wait for a person");
                approvals.park(runId, prompt, response, tools, pause.getToolCallIds());
                history.add(reply);
                // The customer hears it from code, not from the model: a fixed, accurate message.
                return new Result(Status.PENDING_APPROVAL, PENDING_MESSAGE, runId, history);
            }
        }
        throw new IllegalStateException("Run " + runId + " did not finish within " + MAX_MODEL_CALLS + " model calls");
    }
}
