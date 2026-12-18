package com.learn.secureagents.payoutagent;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.agentexecution.RequestContext;
import org.a2aproject.sdk.server.tasks.AgentEmitter;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.TaskNotCancelableError;
import org.a2aproject.sdk.spec.TextPart;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import com.learn.secureagents.shared.Caller;

/**
 * The payout agent's brain, plugged into the A2A SDK as an {@link AgentExecutor}.
 * <p>
 * spring-ai-a2a also ships {@code DefaultAgentExecutor}, which hands the message to a
 * ChatClient. We do not use it here on purpose: whether money moves is decided by plain
 * code ({@link PayoutDesk}), never by a model.
 * <p>
 * Who is asking? The SDK runs this method on its own thread pool and, in spring-ai-a2a
 * 0.4.0, passes an {@code UnauthenticatedUser} in the call context. So the agent reads the
 * verified JWT from Spring Security's context instead, which {@link PayoutAgent} copies onto
 * the SDK's threads. If it is missing, we refuse: fail closed.
 */
public class PayoutExecutor implements AgentExecutor {

    private final PayoutDesk desk;

    public PayoutExecutor(PayoutDesk desk) {
        this.desk = desk;
    }

    @Override
    public void execute(RequestContext context, AgentEmitter emitter) throws A2AError {
        // One event per request, and it is final (completed or rejected). We do not emit
        // "submitted" first: see A2aLibraryFixes, gap 3.
        Caller caller = currentCaller();
        if (caller == null) {
            emitter.reject(agentSays("no verified caller on this request"));
            return;
        }
        Map<?, ?> data = context.getMessage() == null ? null : context.getMessage().parts().stream()
                .filter(DataPart.class::isInstance).map(p -> ((DataPart) p).data())
                .filter(Map.class::isInstance).map(d -> (Map<?, ?>) d).findFirst().orElse(null);
        if (data == null || data.get("claimId") == null || data.get("amount") == null) {
            emitter.reject(agentSays("expected a data part with claimId and amount"));
            return;
        }
        PayoutDesk.Decision decision = desk.decide(caller, data.get("claimId").toString(),
                new BigDecimal(data.get("amount").toString()));
        if (decision.approved()) {
            emitter.complete(agentSays(decision.reason()));
        }
        else {
            emitter.reject(agentSays(decision.reason()));
        }
    }

    @Override
    public void cancel(RequestContext context, AgentEmitter emitter) throws A2AError {
        throw new TaskNotCancelableError(); // a payout decision is instant; nothing to cancel
    }

    /** The person (and acting client) behind this request, from the verified access token. */
    static Caller currentCaller() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth instanceof JwtAuthenticationToken jwt ? Caller.from((Jwt) jwt.getPrincipal()) : null;
    }

    private static Message agentSays(String text) {
        return Message.builder().role(Message.Role.ROLE_AGENT).messageId(UUID.randomUUID().toString())
                .parts(new TextPart(text)).build();
    }
}
