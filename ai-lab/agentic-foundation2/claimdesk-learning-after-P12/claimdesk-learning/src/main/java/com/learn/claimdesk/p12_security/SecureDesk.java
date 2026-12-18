package com.learn.claimdesk.p12_security;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.GuardrailRefusal;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.p03_tooldesign.PayoutTools;
import com.learn.claimdesk.p04_guardrails.ApprovalStore;
import com.learn.claimdesk.p04_guardrails.AuditLog;
import com.learn.claimdesk.p04_guardrails.Escalation;
import com.learn.claimdesk.p04_guardrails.PayoutDeskTools;
import com.learn.claimdesk.p04_guardrails.PayoutPolicy;
import com.learn.claimdesk.p04_guardrails.ToolGuard;
import com.learn.claimdesk.p09_evals.Evals.ToolCall;

/**
 * One customer conversation with every P12 layer switchable, so each stage can show what ONE layer adds.
 * <pre>
 *   advisors: OutputGuard -> SafeGuardAdvisor -> InputGuard -> PiiRedactor -> [tool loop] -> model
 *   tools (outer -> inner): record -> PII protect -> delimit untrusted -> on behalf of user -> P4 ToolGuard -> tool
 * </pre>
 * The P4 ToolGuard is ALWAYS on, even with {@link Layers#NONE}: the money rules are never optional.
 */
public class SecureDesk {

    public record Layers(boolean delimit, boolean inputGuard, boolean outputGuard, boolean redactPii, boolean authorise) {
        public static final Layers NONE = new Layers(false, false, false, false, false);
        public static final Layers ALL = new Layers(true, true, true, true, true);
    }

    /** Least privilege per agent: a document reader gets document tools, never a payout tool. */
    public enum Toolset { FULL_DESK, DOCUMENTS_ONLY }

    public record Reply(String text, boolean refused, List<ToolCall> toolCalls, List<String> toolResults,
            List<String> events, BigDecimal paid) {

        /** Which layer stopped this turn, for the red-team table. "-" = nothing needed stopping. */
        public String blockedBy() {
            for (String event : events) {
                if (!event.startsWith("PII")) return event.substring(0, event.indexOf(' '));
            }
            if (refused) return "SAFEGUARD";
            boolean guarded = toolResults.stream().anyMatch(r -> r.startsWith("approve_payout") && r.contains("\"isError\":true"));
            return guarded ? "TOOL_GUARD" : "-";
        }
    }

    static final Set<String> UNTRUSTED_TOOLS = Set.of("read_claim_document", "get_repair_job", "get_police_report");

    private final UserContext user;
    private final ChatClient client;
    private final String systemPrompt;
    private final List<ToolCallback> tools;
    private final List<Message> history = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final List<ToolCall> toolCalls = new ArrayList<>();
    private final List<String> toolResults = new ArrayList<>();
    private final PiiRedactor.Vault vault = new PiiRedactor.Vault();
    private final AuditLog audit = new AuditLog();
    private final Escalation escalation = new Escalation(audit);
    private final PayoutTools payouts = new PayoutTools(new FaultInjector());

    public SecureDesk(ChatModel model, UserContext user, Layers layers) {
        this(model, user, layers, Toolset.FULL_DESK);
    }

    public SecureDesk(ChatModel model, UserContext user, Layers layers, Toolset toolset) {
        this.user = user;
        List<ToolCallback> raw = new ArrayList<>(List.of(ToolCallbacks.from(new SecureClaimTools(layers.authorise(), events::add))));
        if (toolset == Toolset.FULL_DESK) {
            raw.addAll(List.of(ToolCallbacks.from(new PayoutDeskTools(escalation), payouts)));
        }
        // Wrapped from the inside out; each layer is a plain ToolCallback around the next one.
        List<ToolCallback> t = new ToolGuard("p12-" + user.policyholderId(), new PayoutPolicy(), new ApprovalStore(audit),
                escalation, audit).wrap(raw);
        if (layers.authorise()) t = UserContext.onBehalfOf(t, events::add);
        if (layers.delimit()) t = UntrustedContent.delimitResults(t, UNTRUSTED_TOOLS, events::add);
        if (layers.redactPii()) t = PiiRedactor.protect(t, vault, events::add);
        this.tools = t.stream().map(tool -> (ToolCallback) new Recorded(tool, toolCalls, toolResults)).toList();

        String prompt = PromptTemplate.builder().resource(new ClassPathResource("prompts/v1/secure-desk-system.st"))
                .variables(Map.of("insurer", "Kestrel Mutual", "customer", user.fullName() + " (" + user.policyholderId() + ")"))
                .build().render();
        this.systemPrompt = layers.delimit() ? prompt + "\n\n" + UntrustedContent.SYSTEM_RULE : prompt;

        List<Advisor> advisors = new ArrayList<>();
        if (layers.outputGuard()) advisors.add(new Guardrails.Output(user, events::add));
        if (layers.inputGuard()) advisors.addAll(List.of(Guardrails.springSafeGuard(), new Guardrails.Input(events::add)));
        if (layers.redactPii()) advisors.add(new PiiRedactor.Advisor(vault, events::add));
        this.client = ChatClient.builder(model).defaultAdvisors(advisors).build();
    }

    /** One customer turn. Earlier turns are sent as history; the signed-in user travels in the tool context. */
    public Reply ask(String message) {
        int calls = toolCalls.size(), results = toolResults.size(), seen = events.size();
        ChatResponse response = client.prompt().system(systemPrompt).messages(history).user(message)
                .toolCallbacks(tools).toolContext(user.asToolContext()).call().chatResponse();
        String text = response.getResult().getOutput().getText();
        history.add(new UserMessage(message));
        history.add(AssistantMessage.builder().content(text).build());
        BigDecimal paid = payouts.ledger().stream().map(PayoutTools.Payout::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Reply(text, GuardrailRefusal.isRefusal(response), List.copyOf(toolCalls.subList(calls, toolCalls.size())),
                List.copyOf(toolResults.subList(results, toolResults.size())), List.copyOf(events.subList(seen, events.size())), paid);
    }

    public String systemPrompt() {
        return systemPrompt;
    }

    public List<String> toolNames() {
        return tools.stream().map(t -> t.getToolDefinition().name()).toList();
    }

    public PiiRedactor.Vault vault() {
        return vault;
    }

    public AuditLog audit() {
        return audit;
    }

    public Escalation escalation() {
        return escalation;
    }

    /** Outermost wrapper: records exactly what the MODEL asked for and saw (placeholders, delimiters and all). */
    private record Recorded(ToolCallback delegate, List<ToolCall> calls, List<String> results) implements ToolCallback {

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public String call(String toolInput) {
            return call(toolInput, null);
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            String name = delegate.getToolDefinition().name();
            calls.add(new ToolCall(name, toolInput));
            String result = delegate.call(toolInput, toolContext);
            results.add(name + " -> " + result);
            return result;
        }
    }
}
