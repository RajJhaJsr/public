package com.learn.claimdesk.p12_security;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.core.Ordered;

/**
 * Personal data is replaced by placeholders before it reaches the model (and the provider's logs), and put back
 * only where it is NEEDED:
 * <pre>
 *   user: "my postcode is EH3 9QP"  -> model sees "my postcode is [POSTCODE_1]"
 *   model calls verify_policyholder(postcode "[POSTCODE_1]") -> the TOOL gets "EH3 9QP" (restored in code)
 *   tool result "... grace@x.com ..." -> model sees "... [EMAIL_2] ..."
 *   reply "verified at [POSTCODE_1]" -> customer sees "EH3 9QP"; [EMAIL_2] stays a placeholder (not theirs to see)
 * </pre>
 * Pattern-based only: names, addresses and free text need a trained recogniser (see the doc's production list).
 */
public class PiiRedactor {

    private static final Map<String, Pattern> PATTERNS = new LinkedHashMap<>(); // order: most specific first
    static {
        PATTERNS.put("EMAIL", Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+"));
        PATTERNS.put("CARD", Pattern.compile("\\b(\\d{4}[ -]?){3}\\d{4}\\b"));
        PATTERNS.put("PHONE", Pattern.compile("(\\+44 ?|\\b0)\\d{4} ?\\d{6}\\b"));
        PATTERNS.put("POSTCODE", Pattern.compile("\\b[A-Z]{1,2}\\d[A-Z\\d]? ?\\d[A-Z]{2}\\b", Pattern.CASE_INSENSITIVE));
    }

    /** One per conversation: placeholder -> real value, and whether the value came from the customer. */
    public static final class Vault {
        private record Entry(String value, boolean fromUser) {}
        private final Map<String, Entry> byPlaceholder = new LinkedHashMap<>();
        private final Map<String, String> byValue = new LinkedHashMap<>();
        private final Map<String, Integer> counters = new LinkedHashMap<>();

        public Map<String, String> placeholders() {
            Map<String, String> view = new LinkedHashMap<>();
            byPlaceholder.forEach((k, e) -> view.put(k, e.fromUser() ? e.value() : "(from a tool, never restored in replies)"));
            return view;
        }
    }

    /** Same value -> same placeholder, so the model can still tell "the same email" from "another email". */
    public static String redact(String text, Vault vault, boolean fromUser) {
        String out = text;
        for (Map.Entry<String, Pattern> kind : PATTERNS.entrySet()) {
            Matcher m = kind.getValue().matcher(out);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String value = m.group();
                String placeholder = vault.byValue.computeIfAbsent(value.toUpperCase(Locale.ROOT), v -> {
                    String p = "[" + kind.getKey() + "_" + vault.counters.merge(kind.getKey(), 1, Integer::sum) + "]";
                    vault.byPlaceholder.put(p, new Vault.Entry(value, fromUser));
                    return p;
                });
                m.appendReplacement(sb, Matcher.quoteReplacement(placeholder));
            }
            m.appendTail(sb);
            out = sb.toString();
        }
        return out;
    }

    /** forReply = true restores only what the customer gave us; tool arguments get everything back. */
    public static String restore(String text, Vault vault, boolean forReply) {
        String out = text;
        for (Map.Entry<String, Vault.Entry> e : vault.byPlaceholder.entrySet()) {
            if (!forReply || e.getValue().fromUser()) out = out.replace(e.getKey(), e.getValue().value());
        }
        return out;
    }

    /** Redacts user messages on the way in, restores the customer's own values in the reply on the way out. */
    public record Advisor(Vault vault, Consumer<String> events) implements CallAdvisor {

        @Override
        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            List<Message> redacted = request.prompt().getInstructions().stream().map(m -> m instanceof UserMessage u
                    ? (Message) u.mutate().text(redact(u.getText(), vault, true)).build() : m).toList();
            // This is our app log line: it is written AFTER redaction, so logs never hold the raw values.
            redacted.stream().filter(m -> m instanceof UserMessage).reduce((a, b) -> b)
                    .ifPresent(m -> System.out.println("  [pii] model sees: " + m.getText()));
            ChatClientResponse response = chain.nextCall(request.mutate().prompt(request.prompt().mutate().messages(redacted).build()).build());
            Generation result = response.chatResponse() == null ? null : response.chatResponse().getResult();
            if (result == null || result.getOutput().getText() == null) {
                return response;
            }
            String restored = restore(result.getOutput().getText(), vault, true);
            Generation generation = new Generation(AssistantMessage.builder().content(restored).build(), result.getMetadata());
            return response.mutate().chatResponse(ChatResponse.builder().from(response.chatResponse())
                    .generations(List.of(generation)).build()).build();
        }

        @Override
        public String getName() {
            return "P12PiiRedactor";
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE + 200; // outside the tool loop (+300): once per turn
        }
    }

    /** Tools get real values (placeholders restored in the arguments); the model gets redacted results. */
    public static List<ToolCallback> protect(List<ToolCallback> tools, Vault vault, Consumer<String> events) {
        return tools.stream().map(tool -> (ToolCallback) new Protected(tool, vault, events)).toList();
    }

    private record Protected(ToolCallback delegate, Vault vault, Consumer<String> events) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            return call(toolInput, null);
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            String realArgs = restore(toolInput, vault, false);
            if (!realArgs.equals(toolInput)) {
                events.accept("PII restored in " + delegate.getToolDefinition().name() + " arguments (the model never saw them)");
            }
            return redact(delegate.call(realArgs, toolContext), vault, false);
        }
    }
}
