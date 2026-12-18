package com.learn.claimdesk.p02_loop;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;

/**
 * DON'T COPY THESE. Three wrong ways to decide that an agent has finished, kept so the stage 4
 * test can show how each one fails. The right rule is in {@link AgentLoop#run}: continue while the
 * stop reason is tool_use, finish on end_turn, and keep a call cap only as a safety net that throws.
 */
public class NaiveLoops {

    public enum StopRule {
        /** Stop as soon as a reply contains text. */
        WHEN_REPLY_HAS_TEXT,
        /** Stop when the reply says "done". */
        WHEN_REPLY_SAYS_DONE,
        /** Stop after a fixed number of model calls and return whatever we have. */
        AFTER_FIXED_CALLS
    }

    /** "Our flows never need more than 3 steps." A guess about the task, used as the stop rule. */
    public static final int FIXED_CALLS = 3;

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager = ToolCallingManager.builder().build();

    public NaiveLoops(ChatModel chatModel) {
        this.chatModel = chatModel;
    }

    /** Returns what the customer would be shown. */
    public String run(StopRule rule, List<Message> startMessages, List<ToolCallback> tools) {
        ToolCallingChatOptions options = ToolCallingChatOptions.builder().toolCallbacks(tools).build();
        List<Message> history = new ArrayList<>(startMessages);
        String answer = "";

        for (int call = 1; ; call++) {
            Prompt prompt = new Prompt(history, options);
            ChatResponse response = chatModel.call(prompt);
            AssistantMessage reply = response.getResult().getOutput();
            String text = reply.getText() == null ? "" : reply.getText();
            if (!text.isBlank()) {
                answer = text;
            }

            boolean stop = switch (rule) {
                // WRONG: one reply can hold text AND tool calls ("Let me look that up" + get_policyholder).
                case WHEN_REPLY_HAS_TEXT -> !text.isBlank();
                // WRONG: "done" is just a word. Models say it mid-task, and may never say it at the end.
                case WHEN_REPLY_SAYS_DONE -> text.toLowerCase(Locale.ROOT).contains("done");
                // WRONG: a count is a guess. When the task needs more steps we silently return half a job.
                case AFTER_FIXED_CALLS -> call >= FIXED_CALLS;
            };
            // (Even a naive loop stops when there is nothing left to run.)
            if (stop || !reply.hasToolCalls()) {
                int skipped = reply.getToolCalls().size();
                System.out.println("[naive " + rule + "] stopped after call " + call
                        + (skipped > 0 ? "; " + skipped + " requested tool call(s) never ran" : ""));
                return answer;
            }
            history = new ArrayList<>(toolCallingManager.executeToolCalls(prompt, response).conversationHistory());
        }
    }
}
