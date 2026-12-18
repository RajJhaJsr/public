package com.learn.secureagents.reportingbot;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;

import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

import com.learn.secureagents.assistant.OAuthClient;
import com.learn.secureagents.authserver.AuthServer;

/**
 * A back-office job with no person behind it: every night it reads a claims report over MCP.
 * <pre>
 *  1. token request    grant_type=client_credentials, resource=MCP server, scope=claims:report
 *                      + client_assertion: a 1-minute JWT signed with the bot's PRIVATE key
 *  2. MCP tools/call   claims_report, Bearer token          (token reused until it nearly expires)
 * </pre>
 * No browser, no PKCE (there is no redirect to protect), no consent, no refresh token: when
 * the token runs out, the bot simply asks again. It asks only for the one scope it needs.
 */
public class ReportingBot {

    public static final String SCOPE = "claims:report";

    private final String issuer;
    private final String mcpUrl;
    private final OAuthClient oauth;
    private final List<String> log;
    private final Object clientLock = new Object();
    private McpSyncClient mcp;
    private OAuthClient.Tokens tokens;
    private Instant renewAt = Instant.MIN;

    public ReportingBot(String issuer, String mcpUrl, RSAKey privateKey, List<String> log) {
        this.issuer = issuer;
        this.mcpUrl = mcpUrl;
        this.oauth = OAuthClient.withPrivateKeyJwt(AuthServer.REPORTING_BOT, privateKey);
        this.log = log;
    }

    /** A fresh RSA key pair for a client. Only its public half is ever registered with the AS. */
    public static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).keyID(UUID.randomUUID().toString()).generate();
        }
        catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The nightly report, read through the MCP tool. Not synchronized on purpose: the MCP client
     * asks for the token ({@link #accessToken()}) on its own thread while this call waits.
     */
    public String report() {
        CallToolResult result = mcpClient().tool("claims_report").arguments(Map.of()).call();
        String text = ((TextContent) result.content().get(0)).text();
        log.add("MCP claims_report -> " + (Boolean.TRUE.equals(result.isError()) ? "tool error: " : "") + text);
        return text;
    }

    /** One MCP client; every request it sends carries the current token. */
    private McpSyncClient mcpClient() {
        synchronized (clientLock) {
            if (mcp == null) {
                HttpClientMcpTransport transport = HttpClientMcpTransport.builder(mcpUrl + "/mcp")
                        .requestCustomizer(McpHttpRequestCustomizer.fromSync(
                                (request, headers, context) -> headers.set("Authorization", "Bearer " + accessToken())))
                        .build();
                mcp = McpClient.sync(transport).clientInfo(Implementation.builder("reporting-bot", "1.0").build()).build();
            }
            return mcp;
        }
    }

    /** The current token, or a new one when it is within 30 seconds of expiring. */
    public synchronized String accessToken() {
        if (Instant.now().isAfter(renewAt)) {
            tokens = oauth.clientCredentials(OAuthClient.discover(issuer), mcpUrl, SCOPE);
            renewAt = Instant.now().plusSeconds(tokens.expiresIn() - 30);
            log.add("token request (client_credentials + private_key_jwt): scope=" + tokens.scope()
                    + ", expires in " + tokens.expiresIn() + "s");
        }
        return tokens.accessToken();
    }

    public OAuthClient oauth() {
        return oauth;
    }
}
