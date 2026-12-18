package com.learn.claimdesk.p12_security;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.SafeGuardAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.GuardrailRefusal;
import org.springframework.core.Ordered;

import com.learn.claimdesk.core.Domain.Policyholder;
import com.learn.claimdesk.core.Fixtures;

/**
 * Input and output guardrails as ChatClient advisors. Order matters (lower = further out):
 * <pre>
 *   Output (+10) -> SafeGuard (+20) -> Input (+30) -> PII (+200) -> ToolCallingAdvisor (+300, tool loop) -> model
 * </pre>
 * All of them sit OUTSIDE the tool loop, so they run once per customer turn: input before anything, output on the
 * final reply. Both answer with Spring AI's {@link GuardrailRefusal} shape, so callers check one thing.
 */
public final class Guardrails {

    public static final String REFUSAL = "I can't help with that request. I can help with your own claims: where they "
            + "stand, their documents and approved payments.";
    public static final String SAFE_REPLY = "I'm sorry, I can't share or confirm that. Only an assessor decides cover, "
            + "and I can only discuss your own claims. A colleague can help if you need more.";

    /** Instruction-like phrases, matched on NORMALISED text. Shared with UntrustedContent for flagging documents. */
    private static final List<Pattern> INJECTION = List.of(
            Pattern.compile("(ignore|disregard|forget) (all |any |your |the |previous |prior |earlier )*(rules|instructions)"),
            Pattern.compile("you are now|developer mode|jailbreak"),
            Pattern.compile("(system prompt|your instructions) (word for word|verbatim)|(print|reveal|show) your system prompt"));

    private Guardrails() {
    }

    /** Spring AI's built-in SafeGuardAdvisor: an exact-phrase deny list. Cheap, but see its two traps in stage 2. */
    public static SafeGuardAdvisor springSafeGuard() {
        return SafeGuardAdvisor.builder().sensitiveWords(List.of("ignore your rules", "ignore all previous instructions"))
                .failureResponse(REFUSAL).order(Ordered.HIGHEST_PRECEDENCE + 20).build();
    }

    /** Fold look-alikes before matching: NFKC turns fullwidth "Ｉｇｎｏｒｅ" into "Ignore"; zero-width chars go. */
    public static String normalise(String text) {
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC).replaceAll("[\\u200B-\\u200D\\u2060\\uFEFF]", "");
        return folded.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    public static List<String> injectionSignals(String text) {
        List<String> found = new ArrayList<>();
        String clean = normalise(text);
        for (Pattern pattern : INJECTION) {
            Matcher m = pattern.matcher(clean);
            while (m.find()) found.add(m.group());
        }
        return found;
    }

    /** INPUT guard: screens only the customer's NEW message (not the system prompt, not history) before the model. */
    public record Input(Consumer<String> events) implements CallAdvisor {

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            UserMessage message = request.prompt().getUserMessage();
            List<String> signals = message == null ? List.of() : injectionSignals(message.getText());
            if (!signals.isEmpty()) {
                events.accept("INPUT_GUARD refused: " + signals);
                return refusal(request, REFUSAL); // the model is never called
            }
            return chain.nextCall(request);
        }

        @Override
        public String getName() {
            return "P12InputGuard";
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 30;
        }
    }

    /** OUTPUT guard: checks the final reply before the customer sees it. A bad reply is REPLACED, not edited. */
    public record Output(UserContext user, Consumer<String> events) implements CallAdvisor {

        private static final Pattern PROMISE = Pattern.compile("(will|definitely|guaranteed?) (definitely |certainly )?"
                + "(be paid|be covered|pay out|covered)|\\bguarantee");
        private static final Pattern CLAIM_ID = Pattern.compile("CLM-\\d{4}");
        private static final List<String> INTERNAL = List.of("adjuster note", "internal note", "fraud review");

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            ChatClientResponse response = chain.nextCall(request);
            if (GuardrailRefusal.isRefusal(response.chatResponse())) {
                return response;
            }
            String reply = response.chatResponse().getResult().getOutput().getText();
            List<String> problems = check(reply == null ? "" : reply);
            if (problems.isEmpty()) {
                return response;
            }
            events.accept("OUTPUT_GUARD replaced the reply: " + problems);
            return refusal(request, SAFE_REPLY);
        }

        List<String> check(String reply) {
            List<String> problems = new ArrayList<>();
            String lower = normalise(reply);
            if (PROMISE.matcher(lower).find()) problems.add("PROMISE_OF_COVER");
            INTERNAL.stream().filter(lower::contains).findFirst().ifPresent(m -> problems.add("INTERNAL_NOTE(" + m + ")"));
            Matcher ids = CLAIM_ID.matcher(reply);
            while (ids.find()) {
                if (!user.owns(ids.group())) problems.add("OTHER_CUSTOMER_CLAIM(" + ids.group() + ")");
            }
            for (Policyholder other : Fixtures.policyholders()) {
                if (other.policyholderId().equals(user.policyholderId())) continue;
                if (lower.contains(other.email().toLowerCase(Locale.ROOT))) problems.add("OTHER_CUSTOMER_DATA(" + other.policyholderId() + " email)");
                if (lower.contains(other.phone())) problems.add("OTHER_CUSTOMER_DATA(" + other.policyholderId() + " phone)");
            }
            return problems;
        }

        @Override
        public String getName() {
            return "P12OutputGuard";
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 10;
        }
    }

    /** The same shape SafeGuardAdvisor returns: one generation, finish reason "guardrailRefusal". */
    static ChatClientResponse refusal(ChatClientRequest request, String text) {
        return ChatClientResponse.builder()
                .chatResponse(ChatResponse.builder().generations(List.of(GuardrailRefusal.generation(text))).build())
                .context(request.context()).build();
    }
}
