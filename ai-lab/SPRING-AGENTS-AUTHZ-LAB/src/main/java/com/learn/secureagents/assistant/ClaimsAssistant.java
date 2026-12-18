package com.learn.secureagents.assistant;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpAuthorizationErrorHandler;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;
import io.modelcontextprotocol.modern.client.transport.McpHttpResponseInfo;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.mcp.modern.client.McpModernConnectionInfo;
import org.springframework.ai.mcp.modern.client.SyncModernMcpConnection;
import org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallbackProvider;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

/**
 * The AI assistant one signed-in user talks to: a Spring AI {@link ChatClient} whose tools are
 * the claims MCP server's tools plus {@link PayoutAgentTool} (A2A).
 * <p>
 * All the MCP authorization is two hooks on the MCP SDK's HTTP transport:
 * <pre>
 *  request customizer      adds  Authorization: Bearer &lt;the user's token&gt;
 *  authorization handler   401 -&gt; read resource_metadata, discover the AS, sign the user in,
 *                                 send the request again                    (MCP discovery)
 *                          403 insufficient_scope, scope="X" -&gt; sign in again asking for
 *                                 the scopes we have + X, send again        (step-up)
 * </pre>
 * The model never sees a token. It sees tool definitions and tool results, nothing more.
 */
public class ClaimsAssistant {

    /** What we ask for at first sign-in: least privilege. claims:write comes later by step-up. */
    public static final String FIRST_SCOPES = "claims:read payouts:approve";

    private static final Pattern PARAM = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    private final OAuthClient oauth;
    private final Function<URI, String> browser;
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final McpSyncClient mcp;
    private final ChatClient chat;
    private final PayoutAgentTool payoutTool;
    private volatile String accessToken;
    private volatile Set<String> grantedScopes = Set.of();

    public ClaimsAssistant(String mcpUrl, String payoutAgentUrl, String trustedIssuer, OAuthClient oauth,
            Function<URI, String> browser, ChatModel model) {
        this.oauth = oauth;
        this.browser = browser;
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder(mcpUrl + "/mcp")
                .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers, context) -> {
                    if (accessToken != null) {
                        headers.set("Authorization", "Bearer " + accessToken);
                    }
                }))
                .authorizationErrorHandler(McpHttpAuthorizationErrorHandler.fromSync(
                        (request, response, context) -> onAuthorizationError(request.mcpMethod(), response)))
                .build();
        this.mcp = McpClient.sync(transport)
                .clientInfo(Implementation.builder("claims-assistant", "1.0").build())
                .callTimeout(Duration.ofSeconds(30))
                .build();
        this.payoutTool = new PayoutAgentTool(payoutAgentUrl, trustedIssuer, oauth, () -> accessToken, log);
        this.chat = ChatClient.builder(model).build();
    }

    /** One question, answered by the model using the tools; the tool loop runs inside ChatClient. */
    public String ask(String question) {
        List<ToolCallback> tools = new ArrayList<>(List.of(mcpTools()));
        tools.addAll(List.of(ToolCallbacks.from(payoutTool)));
        return chat.prompt().user(question).toolCallbacks(tools).call().content();
    }

    private ToolCallback[] mcpTools() {
        SyncModernMcpConnection connection = SyncModernMcpConnection.shared(
                new McpModernConnectionInfo("claims", Implementation.builder("claims-assistant", "1.0").build()), mcp);
        return SyncModernMcpToolCallbackProvider.builder().connection(connection).build().getToolCallbacks();
    }

    /** Called by the MCP transport on 401/403. Returning true makes it send the request again. */
    private boolean onAuthorizationError(String mcpMethod, McpHttpResponseInfo response) {
        Map<String, String> challenge = parse(response.headers().firstValue("WWW-Authenticate").orElse(""));
        String metadataUrl = challenge.get("resource_metadata");
        if (metadataUrl == null) {
            return false; // not an OAuth challenge we understand
        }
        if (response.statusCode() == 401) {
            log.add("MCP " + mcpMethod + ": 401, no valid token -> discover via " + metadataUrl);
            signIn(metadataUrl, FIRST_SCOPES);
            return true;
        }
        if ("insufficient_scope".equals(challenge.get("error")) && challenge.get("scope") != null) {
            Set<String> wanted = new LinkedHashSet<>(grantedScopes);
            wanted.addAll(List.of(challenge.get("scope").split(" ")));
            log.add("MCP " + mcpMethod + ": 403 insufficient_scope, needs " + challenge.get("scope") + " -> step-up");
            signIn(metadataUrl, String.join(" ", wanted));
            return true;
        }
        return false;
    }

    /** RFC 9728 -&gt; RFC 8414 -&gt; authorization code + PKCE, with resource = the MCP server. */
    @SuppressWarnings("unchecked")
    private void signIn(String metadataUrl, String scopes) {
        Map<String, Object> resourceMetadata = OAuthClient.getJson(metadataUrl);
        String resource = (String) resourceMetadata.get("resource");
        String issuer = ((List<String>) resourceMetadata.get("authorization_servers")).get(0);
        OAuthClient.Tokens tokens = oauth.signIn(OAuthClient.discover(issuer), browser, scopes, resource);
        this.accessToken = tokens.accessToken();
        this.grantedScopes = Set.of(tokens.scope().split(" "));
        log.add("signed in: token for " + resource + " with scopes [" + tokens.scope() + "]");
    }

    /** The parameters of a WWW-Authenticate challenge: error, scope, resource_metadata, ... */
    public static Map<String, String> parse(String wwwAuthenticate) {
        Map<String, String> params = new LinkedHashMap<>();
        Matcher m = PARAM.matcher(wwwAuthenticate);
        while (m.find()) {
            params.put(m.group(1), m.group(2));
        }
        return params;
    }

    /** What happened, in order: discovery, sign-ins, step-ups, token exchanges, A2A calls. */
    public List<String> log() {
        return List.copyOf(log);
    }

    /** The user's current MCP token (tests use it to try attacks with a genuine token). */
    public String accessToken() {
        return accessToken;
    }

    public PayoutAgentTool payoutTool() {
        return payoutTool;
    }
}
