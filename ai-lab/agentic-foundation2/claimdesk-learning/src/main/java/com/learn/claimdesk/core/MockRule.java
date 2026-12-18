package com.learn.claimdesk.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Predicate;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * One scripted behaviour of {@link MockChatModel}: a name, a condition on the Prompt, and a reply.
 * It reads like a sentence: {@code rule("find claim").whenUserSays("status of my claim")
 * .thenCallTool("get_claim", "{\"claimId\":\"CLM-1001\"}")}. Conditions only look at the Prompt:
 * like a real model API, the mock remembers nothing between calls.
 */
public class MockRule {

    /** What the rule sends back, before MockChatModel applies max_tokens and stop sequences. */
    public record Reply(String text, List<ToolCallSpec> toolCalls, String stopReason) {}

    /** A tool the "model" asks the application to run. MockChatModel gives each call an id. */
    public record ToolCallSpec(String name, String argumentsJson) {}

    private final String name;
    private final List<String> conditionTexts = new ArrayList<>();
    private Predicate<Prompt> condition = prompt -> true;
    private Function<Prompt, String> text = prompt -> null;
    private final List<ToolCallSpec> toolCalls = new ArrayList<>();
    private Function<Prompt, ToolCallSpec> toolPicker; // P3: optional, picks a tool at call time
    private String stopReason = MockChatModel.END_TURN;

    private MockRule(String name) {
        this.name = name;
    }

    public static MockRule rule(String name) {
        return new MockRule(name);
    }

    // ---------------------------------------------------------------- conditions (all must hold)

    /** The NEWEST message is a user message containing the phrase (case-insensitive). */
    public MockRule whenUserSays(String phrase) {
        // Only the newest message counts. Otherwise, after a tool result comes back, the same
        // user question would match again and the "model" would loop forever.
        return addCondition("user says '" + phrase + "'", prompt -> {
            Message last = newest(prompt);
            return last.getMessageType() == MessageType.USER && contains(last.getText(), phrase);
        });
    }

    /** The newest message carries a result from this tool: the app just ran it for us. */
    public MockRule whenLastToolResultFrom(String toolName) {
        return addCondition("last tool result from " + toolName,
                prompt -> newest(prompt) instanceof ToolResponseMessage results
                        && results.getResponses().stream().anyMatch(r -> r.name().equals(toolName)));
    }

    /** An EARLIER message (not the newest, not the system prompt) contains the phrase. */
    public MockRule andHistoryMentions(String phrase) {
        return addCondition("history mentions '" + phrase + "'", prompt -> {
            List<Message> messages = prompt.getInstructions();
            for (Message message : messages.subList(0, messages.size() - 1)) {
                if (message.getMessageType() != MessageType.SYSTEM && contains(message.getText(), phrase)) {
                    return true;
                }
            }
            return false;
        });
    }

    /**
     * The latest USER message contains the phrase, even when tool results came after it. (Added in P2.)
     * During a tool loop the newest message is a tool result, but the question that started the turn
     * is still the latest user message, so rules use this to stay on the right track.
     */
    public MockRule andUserAsked(String phrase) {
        return addCondition("user asked '" + phrase + "'", prompt -> contains(latestUserText(prompt), phrase));
    }

    /** The newest message is a tool result whose data contains the phrase, e.g. an error text. (Added in P2.) */
    public MockRule andToolResultMentions(String phrase) {
        return addCondition("tool result mentions '" + phrase + "'",
                prompt -> newest(prompt) instanceof ToolResponseMessage results
                        && results.getResponses().stream().anyMatch(r -> contains(r.responseData(), phrase)));
    }

    /**
     * The model has asked for this tool fewer than {@code times} times so far in the prompt. (Added in P3.)
     * Lets a rule say "retry once": after the second call the rule stops matching.
     */
    public MockRule andToolCalledFewerThan(String toolName, int times) {
        return addCondition(toolName + " called < " + times + "x", prompt -> {
            int calls = 0;
            for (Message message : prompt.getInstructions()) {
                if (message instanceof AssistantMessage assistant) {
                    calls += (int) assistant.getToolCalls().stream().filter(c -> c.name().equals(toolName)).count();
                }
            }
            return calls < times;
        });
    }

    /** The system prompt contains the phrase. */
    public MockRule andSystemSays(String phrase) {
        return addCondition("system says '" + phrase + "'",
                prompt -> contains(prompt.getSystemMessage().getText(), phrase));
    }

    /**
     * Any condition on the whole Prompt, with a description for the "no rule matched" report. (Added in P5.)
     * Lets a project script its own SIMULATION, e.g. "the model only notices facts near the start or end".
     */
    public MockRule andPromptMatches(String description, Predicate<Prompt> test) {
        return addCondition(description, test);
    }

    // ---------------------------------------------------------------- replies

    /** A plain text answer; stop reason end_turn. */
    public MockRule thenAnswer(String answer) {
        return answerWith(prompt -> answer, MockChatModel.END_TURN);
    }

    /**
     * An answer written from what is in the Prompt, e.g. quoting a retrieved document. (Added in P6.)
     * Lets a project script a SIMULATION of "the model writes its answer from the tool results".
     */
    public MockRule thenAnswerWith(Function<Prompt, String> answer) {
        return answerWith(answer, MockChatModel.END_TURN);
    }

    /**
     * SIMULATION: the model declines (stop reason "refusal"). The text is whatever it had produced
     * before it was stopped: often empty, sometimes a fragment. Callers must discard it.
     */
    public MockRule thenRefuse(String partialOutput) {
        return answerWith(prompt -> partialOutput, MockChatModel.REFUSAL);
    }

    /** Ask the application to run a tool; stop reason tool_use. */
    public MockRule thenCallTool(String toolName, String argumentsJson) {
        toolCalls.add(new ToolCallSpec(toolName, argumentsJson));
        this.stopReason = MockChatModel.TOOL_USE;
        return this;
    }

    /**
     * Ask for a tool that a function picks from the Prompt, e.g. from the tool definitions it carries.
     * (Added in P3 for the SIMULATION of choosing a tool by its description.)
     */
    public MockRule thenCallToolPickedBy(Function<Prompt, ToolCallSpec> picker) {
        this.toolPicker = picker;
        this.stopReason = MockChatModel.TOOL_USE;
        return this;
    }

    /** Another tool call in the SAME reply (parallel tool use). */
    public MockRule andCallTool(String toolName, String argumentsJson) {
        return thenCallTool(toolName, argumentsJson);
    }

    /** Text sent in the same reply as tool calls, e.g. "Let me check that for you." */
    public MockRule withText(String preamble) {
        this.text = prompt -> preamble;
        return this;
    }

    /**
     * Continue an answer that max_tokens cut off. The part already delivered is the newest
     * assistant message in the prompt, so the reply is the rest of the full answer.
     */
    public MockRule thenContinue(String fullAnswer) {
        return answerWith(prompt -> {
            String sent = newestAssistantText(prompt);
            return fullAnswer.startsWith(sent) ? fullAnswer.substring(sent.length()) : fullAnswer;
        }, MockChatModel.END_TURN);
    }

    // ---------------------------------------------------------------- used by MockChatModel

    public String name() {
        return name;
    }

    boolean matches(Prompt prompt) {
        return condition.test(prompt);
    }

    Reply reply(Prompt prompt) {
        List<ToolCallSpec> calls = new ArrayList<>(toolCalls);
        if (toolPicker != null) {
            calls.add(toolPicker.apply(prompt));
        }
        return new Reply(text.apply(prompt), List.copyOf(calls), stopReason);
    }

    @Override
    public String toString() {
        return "\"" + name + "\" when " + (conditionTexts.isEmpty() ? "always" : String.join(" and ", conditionTexts));
    }

    static Message newest(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        return messages.get(messages.size() - 1);
    }

    private MockRule addCondition(String description, Predicate<Prompt> extra) {
        conditionTexts.add(description);
        condition = condition.and(extra);
        return this;
    }

    private MockRule answerWith(Function<Prompt, String> replyText, String replyStopReason) {
        this.text = replyText;
        this.stopReason = replyStopReason;
        return this;
    }

    private static String newestAssistantText(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.ASSISTANT && messages.get(i).getText() != null) {
                return messages.get(i).getText();
            }
        }
        return "";
    }

    private static String latestUserText(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.USER) {
                return messages.get(i).getText();
            }
        }
        return "";
    }

    private static boolean contains(String text, String phrase) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(phrase.toLowerCase(Locale.ROOT));
    }
}
