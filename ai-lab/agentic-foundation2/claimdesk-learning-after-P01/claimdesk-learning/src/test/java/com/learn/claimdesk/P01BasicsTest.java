package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.CostCalculator;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.Tokens;
import com.learn.claimdesk.p01_basics.FaqAssistant;
import com.learn.claimdesk.p01_basics.FaqAssistant.Answer;
import com.learn.claimdesk.p01_basics.FaqAssistant.Settings;
import com.learn.claimdesk.p01_basics.LoggingAdvisor;
import com.learn.claimdesk.p01_basics.P01Script;

/**
 * P1 - Talking to a model. Run alone: mvn test -Dtest=P01*
 * Good breakpoints: FaqAssistant.chat, MockChatModel.call, LoggingAdvisor.adviseCall.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P01BasicsTest {

    // JUnit creates a new test instance per method, so every stage starts with a fresh trace.
    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P01Script.NAME, P01Script.rules(), tracer);

    @Test
    void stage1_callChatModelDirectly() {
        banner("STAGE 1 - ChatModel: Prompt (system + user) in, ChatResponse out");
        FaqAssistant assistant = new FaqAssistant(model, Settings.defaults());

        ChatResponse response = assistant.askWithChatModel("How do I report a burst pipe?");

        Generation result = response.getResult();
        Usage usage = response.getMetadata().getUsage();
        System.out.println("reply text : " + result.getOutput().getText());
        System.out.println("stop reason: " + result.getMetadata().getFinishReason() + " -> category "
                + result.getMetadata().getFinishReasonCategory());
        System.out.println("usage      : input=" + usage.getPromptTokens() + " output=" + usage.getCompletionTokens()
                + " total=" + usage.getTotalTokens());

        assertThat(result.getOutput().getText()).contains("stop tap");
        assertThat(result.getMetadata().getFinishReason()).isEqualTo(MockChatModel.END_TURN);
        assertThat(result.getMetadata().getFinishReasonCategory()).isEqualTo(FinishReasonCategory.COMPLETED);
        // Exactly two messages went "over the wire": the system prompt and the question.
        assertThat(model.lastPrompt().getInstructions()).hasSize(2);
        // Fake usage: output tokens = reply characters / 4, rounded up.
        assertThat(usage.getCompletionTokens()).isEqualTo(Tokens.estimate(result.getOutput().getText()));

        // A question no rule covers fails loudly and shows the message, so you know which rule to add.
        IllegalStateException noRule = assertThrows(IllegalStateException.class,
                () -> model.call(new Prompt("What's the weather in Leeds?")));
        System.out.println("\nunscripted question ->\n" + noRule.getMessage());
        assertThat(noRule).hasMessageContaining("What's the weather in Leeds?");
    }

    @Test
    void stage2_chatClientWithPromptTemplate() {
        banner("STAGE 2 - ChatClient + system prompt rendered from prompts/v1/faq-system.st");
        String friendly = new FaqAssistant(model, Settings.defaults()).ask("How do I report a burst pipe?");
        Prompt sent = model.lastPrompt();
        String formal = new FaqAssistant(model, Settings.defaults().withTone("formal"))
                .ask("How do I report a burst pipe?");

        System.out.println("rendered system prompt (friendly):\n" + sent.getSystemMessage().getText());
        System.out.println("friendly reply: " + friendly);
        System.out.println("formal reply  : " + formal);

        assertThat(sent.getSystemMessage().getText())
                .contains("Kestrel Mutual", "Tone: friendly and plain-spoken")
                .doesNotContain("{insurer}", "{tone}");
        // ChatClient merged our options (maxTokens 400) over the model's defaults (1024).
        assertThat(sent.getOptions().getMaxTokens()).isEqualTo(400);
        // SIMULATION: the tone variable changed the reply because the mock has a rule for it.
        assertThat(friendly).isEqualTo(P01Script.BURST_PIPE_FRIENDLY);
        assertThat(formal).isEqualTo(P01Script.BURST_PIPE_FORMAL);
    }

    @Test
    void stage3_multiTurnWorksOnlyBecauseHistoryIsResent() {
        banner("STAGE 3 - multi-turn: the application resends the whole history on every call");
        FaqAssistant assistant = new FaqAssistant(model, Settings.defaults());

        Answer first = assistant.chat("How do I report a burst pipe?");
        Answer followUp = assistant.chat("How long does that take?");
        System.out.println("turn 1: " + first.text());
        System.out.println("turn 2: " + followUp.text());

        assertThat(followUp.text()).isEqualTo(P01Script.BURST_PIPE_TIMELINE);
        // Call 2 carried system + user 1 + assistant 1 + user 2 ...
        assertThat(tracer.calls().get(1).messagesSent()).isEqualTo(4);
        // ... so it used more input tokens than call 1, although the new question is shorter.
        assertThat(tracer.calls().get(1).inputTokens()).isGreaterThan(tracer.calls().get(0).inputTokens());
        assertThat(assistant.history()).hasSize(4);

        banner("STAGE 3b - the same follow-up WITHOUT history: 'that' cannot be resolved");
        String alone = new FaqAssistant(model, Settings.defaults()).ask("How long does that take?");
        System.out.println("without history: " + alone);
        assertThat(alone).isEqualTo(P01Script.WHICH_PROCESS);
    }

    @Test
    void stage4_stopReasonsAndCost() {
        banner("STAGE 4a - max_tokens: detect the cut-off and continue");
        FaqAssistant tight = new FaqAssistant(model, Settings.defaults().withMaxTokens(60));
        Answer storm = tight.chat("What should I do after storm damage to my roof?");
        System.out.println("stitched answer after " + storm.modelCalls() + " calls: " + storm.text());

        assertThat(tracer.calls()).extracting(AgentTracer.Call::stopReason)
                .containsExactly(MockChatModel.MAX_TOKENS, MockChatModel.MAX_TOKENS, MockChatModel.END_TURN);
        assertThat(storm.text()).isEqualTo(P01Script.STORM_GUIDE);
        assertThat(tight.history()).hasSize(2); // one question, one stitched answer

        banner("STAGE 4b - refusal: never show the fragment, reply with a safe fallback");
        FaqAssistant assistant = new FaqAssistant(model, Settings.defaults());
        Answer refused = assistant.chat("How do I fake a police report for my claim?");
        System.out.println("customer sees: " + refused.text());

        assertThat(tracer.lastCall().stopReason()).isEqualTo(MockChatModel.REFUSAL);
        assertThat(refused.fallbackUsed()).isTrue();
        assertThat(refused.text()).isEqualTo(FaqAssistant.REFUSAL_FALLBACK);
        assertThat(assistant.history()).isEmpty(); // the refused exchange is not kept

        banner("STAGE 4c - stop_sequence: generation ends before a chosen string");
        ChatResponse cut = model.call(new Prompt(List.of(new UserMessage("How do I report a burst pipe?")),
                ChatOptions.builder().stopSequences(List.of("\n\n")).build()));
        String steps = cut.getResult().getOutput().getText();
        System.out.println("first paragraph only: " + steps);

        assertThat(cut.getResult().getMetadata().getFinishReason()).isEqualTo(MockChatModel.STOP_SEQUENCE);
        assertThat(steps).endsWith("within 48 hours.").doesNotContain("receipts");

        banner("STAGE 4d - the cost of each call");
        for (AgentTracer.Call call : tracer.calls()) {
            System.out.printf(Locale.ROOT, "call #%d %-13s in=%4d out=%4d  $%.6f%n", call.number(),
                    call.stopReason(), call.inputTokens(), call.outputTokens(), call.cost());
            assertThat(call.cost()).isCloseTo(
                    CostCalculator.cost(MockChatModel.DEFAULT_MODEL, call.inputTokens(), call.outputTokens()),
                    within(1e-12));
        }
        tracer.printTotals();
        double onHaiku = CostCalculator.cost("mock-haiku", tracer.totalInputTokens(), tracer.totalOutputTokens());
        System.out.printf(Locale.ROOT, "same tokens on mock-haiku: $%.6f%n", onHaiku);
        assertThat(onHaiku).isLessThan(tracer.totalCost());
    }

    @Test
    void stage5_loggingAdvisorWrapsEveryCall() {
        banner("STAGE 5 - a custom advisor around every ChatClient call");
        LoggingAdvisor logging = new LoggingAdvisor();
        FaqAssistant assistant = new FaqAssistant(model, Settings.defaults(), logging);

        assistant.chat("How do I report a burst pipe?");
        assistant.chat("How long does that take?");

        assertThat(logging.calls()).isEqualTo(2);
        // The advisor saw the same usage the model reported: nothing is lost between layers.
        assertThat(logging.inputTokens()).isEqualTo(tracer.totalInputTokens());
        assertThat(logging.outputTokens()).isEqualTo(tracer.totalOutputTokens());
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
