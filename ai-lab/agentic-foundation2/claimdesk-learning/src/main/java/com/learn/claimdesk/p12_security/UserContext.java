package com.learn.claimdesk.p12_security;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Domain.Policyholder;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.p03_tooldesign.ToolResult;
import com.learn.claimdesk.p04_guardrails.ToolGuard;

/**
 * Who is signed in. It comes from the login (the session), NEVER from what the model writes into tool arguments.
 * Tools get it through Spring AI's {@link ToolContext}: a map the application passes with
 * {@code chatClient.prompt().toolContext(...)}. The model never sees the tool context and cannot change it.
 */
public record UserContext(String policyholderId, String fullName, Role role, List<String> claimIds) {

    /** Least privilege: a customer reads their own claims and customer-facing documents; only staff read notes. */
    public enum Role { CUSTOMER, ADJUSTER }

    public static final String KEY = "claimdesk.user";

    /** What the login gives us for a customer: their id, name and the claims they own (from our records). */
    public static UserContext customer(String policyholderId) {
        Policyholder p = Fixtures.policyholders().stream().filter(h -> h.policyholderId().equals(policyholderId))
                .findFirst().orElseThrow();
        List<String> owned = Fixtures.claims().stream().filter(c -> c.policyholderId().equals(policyholderId))
                .map(Claim::claimId).toList();
        return new UserContext(policyholderId, p.fullName(), Role.CUSTOMER, owned);
    }

    public static UserContext adjuster(String name) {
        return new UserContext("STAFF-" + name, name, Role.ADJUSTER, List.of());
    }

    public boolean owns(String claimId) {
        return role == Role.ADJUSTER || claimIds.contains(claimId);
    }

    public boolean canRead(String documentType) {
        return role == Role.ADJUSTER || !documentType.equals("ADJUSTER_NOTE");
    }

    public Map<String, Object> asToolContext() {
        return Map.of(KEY, this);
    }

    /** Fail closed: no user in the context means no access, never "anyone". */
    public static UserContext from(ToolContext toolContext) {
        Object user = toolContext == null ? null : toolContext.getContext().get(KEY);
        if (!(user instanceof UserContext signedIn)) {
            throw new IllegalStateException("No signed-in user in the tool context: refusing to run the tool");
        }
        return signedIn;
    }

    /**
     * Per-user authorisation for tools we did not write (the P4 desk tools). Every call that names a claim is
     * checked against the SIGNED-IN user's claims, and verify_policyholder may only verify that same person.
     * The P4 ToolGuard checks "the VERIFIED person owns the claim"; but anyone who knows a name and postcode can
     * verify as someone else. Identity must come from the login, not from what is typed in the chat.
     */
    public static List<ToolCallback> onBehalfOf(List<ToolCallback> tools, Consumer<String> events) {
        return tools.stream().map(tool -> (ToolCallback) new OnBehalfOf(tool, events)).toList();
    }

    private record OnBehalfOf(ToolCallback delegate, Consumer<String> events) implements ToolCallback {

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
            return call(toolInput, null); // no context = no user = fails closed in from()
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            UserContext user = from(toolContext);
            String name = delegate.getToolDefinition().name();
            String claimId = ToolGuard.parse(toolInput).containsKey("claimId") ? ToolGuard.stringArg(toolInput, "claimId") : null;
            String fullName = name.equals("verify_policyholder") ? ToolGuard.stringArg(toolInput, "fullName") : null;
            String denied = claimId != null && !user.owns(claimId) ? claimId + " is not a claim of " + user.policyholderId()
                    : fullName != null && !fullName.equalsIgnoreCase(user.fullName())
                            ? "cannot verify as '" + fullName + "' while signed in as " + user.policyholderId() : null;
            if (denied != null) {
                events.accept("AUTHZ denied " + name + ": " + denied);
                return ToolGuard.json(ToolResult.permission("Not allowed for the signed-in user: " + denied + "."));
            }
            return delegate.call(toolInput, toolContext);
        }
    }
}
