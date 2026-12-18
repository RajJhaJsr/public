package com.learn.claimdesk.p01_basics;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

import com.learn.claimdesk.core.MockChatModel;

/**
 * Claims FAQ assistant ("How do I report a burst pipe?"). It shows three ways to talk to a model:
 * raw ChatModel (stage 1), one-shot ChatClient with a prompt template (stage 2), and a multi-turn
 * chat that owns its history and handles stop reasons (stages 3-5).
 */
public class FaqAssistant {

    /** Knobs we change without touching code: model options and prompt-template variables. */
    public record Settings(String promptVersion, String insurer, String tone, String model, Double temperature,
            int maxTokens) {

        public static Settings defaults() {
            // temperature null = don't send it. Current Claude models reject sampling parameters.
            return new Settings("v1", "Kestrel Mutual", "friendly and plain-spoken", MockChatModel.DEFAULT_MODEL,
                    null, 400);
        }

        public Settings withTone(String newTone) {
            return new Settings(promptVersion, insurer, newTone, model, temperature, maxTokens);
        }

        public Settings withMaxTokens(int newMaxTokens) {
            return new Settings(promptVersion, insurer, tone, model, temperature, newMaxTokens);
        }
    }

    /** What the customer sees, plus how we got it. */
    public record Answer(String text, String stopReason, int modelCalls, boolean fallbackUsed) {
    }

    public static final String CONTINUE_REQUEST = "Please continue exactly where you stopped.";
    public static final String REFUSAL_FALLBACK = "I'm sorry, I can't help with that. I can explain how to "
            + "report a genuine loss, or put you in touch with our claims team.";
    static final int MAX_CONTINUATIONS = 3; // safety net that raises an error, not the normal stop rule

    private final ChatModel chatModel;
    private final ChatClient chatClient;
    private final Settings settings;
    private final Resource systemTemplate;
    private final List<Message> history = new ArrayList<>(); // the APPLICATION owns the conversation

    public FaqAssistant(ChatModel chatModel, Settings settings, Advisor... advisors) {
        this.chatModel = chatModel;
        this.settings = settings;
        // Versioned template file instead of a long string in code: prompts/v1/faq-system.st
        this.systemTemplate = new ClassPathResource("prompts/" + settings.promptVersion() + "/faq-system.st");
        this.chatClient = ChatClient.builder(chatModel).defaultAdvisors(advisors).build();
    }

    /** Stage 1. Low level: we build the whole Prompt (messages + options) and get the raw ChatResponse. */
    public ChatResponse askWithChatModel(String question) {
        Prompt prompt = new Prompt(List.of(
                new SystemMessage("You are a claims FAQ assistant for " + settings.insurer()
                        + ". Answer in under 120 words."),
                new UserMessage(question)),
                options().build());
        return chatModel.call(prompt);
    }

    /** Stage 2. High level: ChatClient renders the template and builds the Prompt. No history is sent. */
    public String ask(String question) {
        return chatClient.prompt()
                .system(this::systemPrompt)
                .user(question)
                .options(options())
                .call()
                .content();
    }

    /** Stages 3-5. One turn of a conversation: history in, stop reasons handled, history updated. */
    public Answer chat(String userText) {
        Generation result = send(history, userText).getResult();
        FinishReasonCategory category = result.getMetadata().getFinishReasonCategory();

        if (category == FinishReasonCategory.FILTERED) {
            // Refusal: the content is empty or a fragment, so never show it. We also keep the
            // exchange out of history: resending it would likely be declined again.
            return new Answer(REFUSAL_FALLBACK, result.getMetadata().getFinishReason(), 1, true);
        }

        StringBuilder text = new StringBuilder(textOf(result));
        int calls = 1;
        while (category == FinishReasonCategory.TRUNCATED) {
            // Cut off by max_tokens. Send the partial answer back as an assistant message and ask
            // for the rest. (The other fix is a higher maxTokens.)
            if (calls > MAX_CONTINUATIONS) {
                throw new IllegalStateException("Answer still cut off after " + MAX_CONTINUATIONS
                        + " continuations; raise maxTokens (now " + settings.maxTokens() + ")");
            }
            List<Message> soFar = new ArrayList<>(history);
            soFar.add(new UserMessage(userText));
            soFar.add(new AssistantMessage(text.toString()));
            result = send(soFar, CONTINUE_REQUEST).getResult();
            category = result.getMetadata().getFinishReasonCategory();
            text.append(textOf(result));
            calls++;
        }

        // Store the stitched answer as ONE assistant message: that is what the customer saw.
        history.add(new UserMessage(userText));
        history.add(new AssistantMessage(text.toString()));
        return new Answer(text.toString(), result.getMetadata().getFinishReason(), calls, false);
    }

    public List<Message> history() {
        return List.copyOf(history);
    }

    private ChatResponse send(List<Message> earlierMessages, String userText) {
        return chatClient.prompt()
                .system(this::systemPrompt)
                .messages(earlierMessages) // the whole history, every time: the API is stateless
                .user(userText)
                .options(options())
                .call()
                .chatResponse();
    }

    /** System prompt = template file + variables. Spring AI's StTemplateRenderer fills {insurer} and {tone}. */
    private void systemPrompt(ChatClient.PromptSystemSpec spec) {
        spec.text(systemTemplate).param("insurer", settings.insurer()).param("tone", settings.tone());
    }

    /** Portable options. ChatClient merges them over the model's defaults (getOptions()). */
    private ChatOptions.Builder<?> options() {
        return ChatOptions.builder()
                .model(settings.model())
                .temperature(settings.temperature())
                .maxTokens(settings.maxTokens());
    }

    private static String textOf(Generation generation) {
        String text = generation.getOutput().getText();
        return text == null ? "" : text;
    }
}
