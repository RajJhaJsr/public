package com.learn.secureagents.assistant;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.a2aproject.sdk.client.Client;
import org.a2aproject.sdk.client.TaskEvent;
import org.a2aproject.sdk.client.config.ClientConfig;
import org.a2aproject.sdk.client.http.A2ACardResolver;
import org.a2aproject.sdk.client.transport.jsonrpc.JSONRPCTransport;
import org.a2aproject.sdk.client.transport.jsonrpc.JSONRPCTransportConfigBuilder;
import org.a2aproject.sdk.client.transport.spi.interceptors.auth.AuthInterceptor;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.OAuth2SecurityScheme;
import org.a2aproject.sdk.spec.SecurityScheme;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskStatus;
import org.a2aproject.sdk.spec.TextPart;
import org.a2aproject.sdk.spec.TransportProtocol;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * A local Spring AI tool that delegates to the payout agent over A2A, on behalf of the user,
 * using the official a2a-java client SDK.
 * <pre>
 *  1. A2ACardResolver: GET the card   which token does the agent want? (securitySchemes)
 *  2. check the card                  tokens go only to OUR authorization server, and the
 *                                     agent's endpoint must be the agent we meant to call
 *  3. token exchange (RFC 8693)       user's token (aud=MCP server)  -&gt;  new token with
 *                                     aud=payout agent, scope payouts:approve, act=us
 *  4. Client + JSONRPCTransport       AuthInterceptor reads the card's security requirement
 *     message/send + Bearer           and adds "Authorization: Bearer &lt;exchanged token&gt;"
 * </pre>
 * We never forward the user's MCP token itself ("token passthrough"): it is for another
 * server, and the payout agent would rightly reject it.
 */
public class PayoutAgentTool {

    private final String agentUrl;
    private final String trustedIssuer;
    private final OAuthClient oauth;
    private final Supplier<String> userToken;
    private final List<String> log;
    private volatile Map<String, Object> lastExchangedClaims;

    public PayoutAgentTool(String agentUrl, String trustedIssuer, OAuthClient oauth, Supplier<String> userToken,
            List<String> log) {
        this.agentUrl = agentUrl;
        this.trustedIssuer = trustedIssuer;
        this.oauth = oauth;
        this.userToken = userToken;
        this.log = log;
    }

    @Tool(name = "ask_payout_agent", description = "Ask the payout agent to approve a payout on a claim.")
    public String askPayoutAgent(@ToolParam(description = "claim id") String claimId,
            @ToolParam(description = "amount to pay") BigDecimal amount,
            @ToolParam(description = "why this payout is due") String reason) throws Exception {
        // 1-2. Read the public card and decide whether we trust what it says.
        AgentCard card = A2ACardResolver.builder().baseUrl(agentUrl).build().getAgentCard();
        String tokenUrl = tokenUrl(card);
        if (!tokenUrl.startsWith(trustedIssuer + "/")) {
            throw new SecurityException("agent card asks for tokens from " + tokenUrl + ", which we do not trust");
        }
        String endpoint = jsonRpcUrl(card);
        if (!endpoint.equals(agentUrl)) {
            throw new SecurityException("agent card points to " + endpoint + ", not to " + agentUrl);
        }

        // 3. A token for THIS agent, carrying who the user is and that we act for them.
        OAuthClient.Tokens delegated = oauth.exchange(OAuthClient.discover(trustedIssuer), userToken.get(),
                endpoint, "payouts:approve");
        lastExchangedClaims = OAuthClient.peek(delegated.accessToken());
        log.add("token exchange: aud=" + lastExchangedClaims.get("aud") + " sub=" + lastExchangedClaims.get("sub")
                + " act=" + lastExchangedClaims.get("act") + " scope=" + lastExchangedClaims.get("scope"));

        // 4. The SDK client. AuthInterceptor asks us for a credential per security scheme the
        //    card requires; for an oauth2 scheme it sends it as a Bearer token.
        AuthInterceptor bearer = new AuthInterceptor((scheme, callContext) -> delegated.accessToken());
        Message message = Message.builder().role(Message.Role.ROLE_USER).messageId(UUID.randomUUID().toString())
                .parts(new TextPart("Approve " + amount + " on " + claimId + ": " + reason),
                        new DataPart(Map.of("claimId", claimId, "amount", amount.toPlainString(), "reason", reason)))
                .build();
        AtomicReference<Task> result = new AtomicReference<>();
        try (Client client = Client.builder(card)
                .clientConfig(ClientConfig.builder().setStreaming(false).build())
                .withTransport(JSONRPCTransport.class, new JSONRPCTransportConfigBuilder().addInterceptor(bearer))
                .addConsumer((event, agentCard) -> {
                    if (event instanceof TaskEvent taskEvent) {
                        result.set(taskEvent.getTask());
                    }
                })
                .build()) {
            client.sendMessage(message);
        }
        TaskStatus status = result.get().status();
        String state = status.state().name().replace("TASK_STATE_", "").toLowerCase();
        String text = status.message() == null ? "" : ((TextPart) status.message().parts().get(0)).text();
        log.add("A2A message/send -> " + state + ": " + text);
        return "Payout agent " + state + ": " + text;
    }

    /** The claims of the last exchanged token (for printing in the walkthrough). */
    public Map<String, Object> lastExchangedClaims() {
        return lastExchangedClaims;
    }

    private static String tokenUrl(AgentCard card) {
        for (SecurityScheme scheme : card.securitySchemes().values()) {
            if (scheme instanceof OAuth2SecurityScheme oauth2 && oauth2.flows().authorizationCode() != null) {
                return oauth2.flows().authorizationCode().tokenUrl();
            }
        }
        throw new SecurityException("agent card declares no oauth2 scheme");
    }

    private static String jsonRpcUrl(AgentCard card) {
        return card.supportedInterfaces().stream()
                .filter(i -> TransportProtocol.JSONRPC.asString().equals(i.protocolBinding()))
                .map(AgentInterface::url).findFirst()
                .orElseThrow(() -> new SecurityException("agent card has no JSON-RPC interface"));
    }
}
