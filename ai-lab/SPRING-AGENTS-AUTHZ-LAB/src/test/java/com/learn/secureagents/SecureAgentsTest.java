package com.learn.secureagents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import com.learn.secureagents.assistant.AssistantModel;
import com.learn.secureagents.assistant.ClaimsAssistant;
import com.learn.secureagents.assistant.DemoBrowser;
import com.learn.secureagents.assistant.OAuthClient;
import com.learn.secureagents.authserver.AuthServer;
import com.learn.secureagents.authserver.ClientAssertions;
import com.learn.secureagents.authserver.Staff;
import com.learn.secureagents.mcpserver.ClaimTools;
import com.learn.secureagents.payoutagent.PayoutAgent;
import com.learn.secureagents.payoutagent.PayoutDesk;
import com.learn.secureagents.reportingbot.ReportingBot;

/**
 * The walkthrough. Three real servers on localhost in this JVM; every call is real HTTP with
 * real signed tokens. Only the model is a mock. Stages share one platform and run in order.
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class SecureAgentsTest {

    static Platform platform;
    static OAuthClient assistantOAuth;
    static OAuthClient.ServerMetadata as;
    static ClaimsAssistant alice;
    static ClaimsAssistant bob;
    static final HttpClient HTTP = HttpClient.newHttpClient();

    @BeforeAll
    static void startServers() {
        platform = Platform.start();
        assistantOAuth = new OAuthClient(AuthServer.ASSISTANT, AuthServer.ASSISTANT_SECRET, AuthServer.REDIRECT_URI);
        as = OAuthClient.discover(platform.issuer());
        alice = assistantFor("alice");
        bob = assistantFor("bob");
    }

    @AfterAll
    static void stopServers() {
        if (platform != null) { // null when start-up failed: report that error, not a second one
            platform.close();
        }
    }

    @Test
    void stage1_discoveryStartsWithA401() throws Exception {
        // An MCP request with no token. The server does not just say no: it says where to go.
        HttpResponse<String> response = post(platform.mcpUrl() + "/mcp", null, Map.of("Mcp-Method", "tools/list"),
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\",\"params\":{}}");
        String challenge = response.headers().firstValue("WWW-Authenticate").orElse("");
        print("1. POST /mcp without a token", "HTTP " + response.statusCode(), "WWW-Authenticate: " + challenge);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(challenge).contains("resource_metadata=\"" + platform.mcpUrl() + "/.well-known/oauth-protected-resource\"");

        // RFC 9728: the MCP server names its authorization server and scopes.
        Map<String, Object> prm = OAuthClient.getJson(platform.mcpUrl() + "/.well-known/oauth-protected-resource");
        print("2. protected resource metadata", prm.toString());
        assertThat(prm.get("resource")).isEqualTo(platform.mcpUrl());
        assertThat(prm.get("authorization_servers")).isEqualTo(List.of(platform.issuer()));

        // RFC 8414: the authorization server's endpoints and abilities.
        print("3. authorization server metadata", "token endpoint " + as.tokenEndpoint(),
                "grants " + as.grantTypes(), "PKCE " + as.pkceMethods());
        assertThat(as.pkceMethods()).contains("S256");
        assertThat(as.grantTypes()).contains("authorization_code", "urn:ietf:params:oauth:grant-type:token-exchange");

        // A2A: the agent card is public and declares how to authenticate.
        Map<String, Object> card = OAuthClient.getJson(platform.payoutUrl() + PayoutAgent.CARD_PATH);
        print("4. payout agent card (public)", "securitySchemes " + card.get("securitySchemes"),
                "securityRequirements " + card.get("securityRequirements"));
        assertThat(card.get("securitySchemes").toString()).contains("oauth2SecurityScheme", "tokenUrl=" + platform.issuer());
        assertThat(card.get("securityRequirements").toString()).contains("payouts:approve");
    }

    @Test
    void stage2_userSignsInWithPkce() throws Exception {
        OAuthClient.Tokens tokens = assistantOAuth.signIn(as, browser("alice"), "claims:read payouts:approve",
                platform.mcpUrl());
        Map<String, Object> claims = OAuthClient.peek(tokens.accessToken());
        String header = new String(Base64.getUrlDecoder().decode(tokens.accessToken().split("\\.")[0]));
        print("alice's access token", "header " + header, "claims " + claims);
        assertThat(header).contains("\"typ\":\"at+jwt\"");                        // RFC 9068
        assertThat(claims.get("aud")).isEqualTo(platform.mcpUrl());                // RFC 8707 (one aud: a string)
        assertThat(claims).containsEntry("sub", "alice").containsEntry("client_id", AuthServer.ASSISTANT)
                .containsEntry("region", "NORTH").containsEntry("payout_limit", "5000");

        // PKCE: a stolen code is useless without the verifier that only the app holds.
        String code = code(assistantOAuth.authorizationUrl(as, "claims:read", platform.mcpUrl(),
                OAuthClient.Pkce.create(), "s1"), "alice");
        assertThatThrownBy(() -> assistantOAuth.redeemCode(as, code, "not-the-verifier", platform.mcpUrl()))
                .hasMessageStartingWith("invalid_grant");

        // A code works once.
        OAuthClient.Pkce pkce = OAuthClient.Pkce.create();
        String code2 = code(assistantOAuth.authorizationUrl(as, "claims:read", platform.mcpUrl(), pkce, "s2"), "alice");
        assistantOAuth.redeemCode(as, code2, pkce.verifier(), platform.mcpUrl());
        assertThatThrownBy(() -> assistantOAuth.redeemCode(as, code2, pkce.verifier(), platform.mcpUrl()))
                .hasMessageStartingWith("invalid_grant");

        // Tokens only for resources on the client's allow-list.
        assertThatThrownBy(() -> assistantOAuth.signIn(as, browser("alice"), "claims:read", "http://evil.example"))
                .hasMessageStartingWith("invalid_target");
        // And a wrong password never gets a code at all.
        assertThatThrownBy(() -> assistantOAuth.signIn(as, new DemoBrowser("alice", "guess", s -> { }),
                "claims:read", platform.mcpUrl())).isInstanceOf(SecurityException.class);
        print("refused", "code + wrong PKCE verifier -> invalid_grant", "code used twice -> invalid_grant",
                "resource not on allow-list -> invalid_target", "wrong password -> no code");
    }

    @Test
    void stage3_mcpToolsCheckScopeThenPerson() {
        // First question: no token yet. The MCP transport's 401 hook discovers, signs alice in, retries.
        String a1 = alice.ask("Summarise CLM-1001");
        print("alice: Summarise CLM-1001", a1);
        assertThat(a1).contains("820.00", "Rear bumper");

        // Region rule (inside the tool): another region's claim is "not found", not "forbidden".
        String a2 = alice.ask("Summarise CLM-1002");
        print("alice: Summarise CLM-1002 (a SOUTH claim)", a2);
        assertThat(a2).contains("claim CLM-1002 not found");

        // Step-up: add_claim_note needs claims:write, which alice's first token does not have.
        String a3 = alice.ask("Add a note to CLM-1001: garage invoice checked");
        print("alice: Add a note to CLM-1001", a3);
        assertThat(a3).contains("Note added to CLM-1001");
        assertThat(platform.mcpServer().getBean(ClaimTools.class).notesOf("CLM-1001"))
                .anyMatch(n -> n.contains("garage invoice checked (by alice)"));

        // Bob may READ his region's claims, and even gets claims:write by step-up (the APP may
        // write), but the tool refuses him: he is not an adjuster (the PERSON may not).
        String b1 = bob.ask("Summarise CLM-1002");
        String b2 = bob.ask("Add a note to CLM-1002: customer called");
        print("bob: Summarise CLM-1002", b1);
        print("bob: Add a note to CLM-1002", b2);
        assertThat(b1).contains("Burst pipe");
        assertThat(b2).contains("only adjusters may add notes");

        print("alice's assistant log", alice.log().toArray(String[]::new));
        assertThat(alice.log()).anyMatch(l -> l.contains("401") && l.contains("discover"))
                .anyMatch(l -> l.contains("403 insufficient_scope, needs claims:write -> step-up"));
    }

    @Test
    void stage4_a2aDelegationByTokenExchange() {
        String a1 = alice.ask("Please approve 820 for CLM-1001");
        Map<String, Object> delegated = alice.payoutTool().lastExchangedClaims();
        print("alice: Please approve 820 for CLM-1001", a1, "exchanged token " + delegated);
        assertThat(a1).contains("Payout agent completed: approved 820");
        // The delegated token: same person, new audience, narrower scope, and who is acting.
        assertThat(delegated).containsEntry("sub", "alice").containsEntry("aud", platform.payoutUrl())
                .containsEntry("scope", "payouts:approve").containsEntry("act", Map.of("sub", AuthServer.ASSISTANT));

        String a2 = alice.ask("Please approve 7500 for CLM-1003");
        String a3 = alice.ask("Please approve 820 for CLM-1001");
        String b1 = bob.ask("Please approve 100 for CLM-1002");
        print("alice: approve 7500 for CLM-1003", a2);
        print("alice: approve 820 for CLM-1001 again", a3);
        print("bob: approve 100 for CLM-1002", b1);
        assertThat(a2).contains("rejected", "over alice's limit of 5000");
        assertThat(a3).contains("rejected", "already approved");
        assertThat(b1).contains("rejected", "bob is not an adjuster");
    }

    @Test
    void stage5_attacksThatMustFail() throws Exception {
        if (alice.accessToken() == null) { // stage 5 run on its own: sign alice in first
            alice.ask("list my claims");
        }
        String aliceMcpToken = alice.accessToken();
        OAuthClient.Tokens readOnly = assistantOAuth.signIn(as, browser("alice"), "claims:read", platform.mcpUrl());
        OAuthClient bot = OAuthClient.withPrivateKeyJwt(AuthServer.REPORTING_BOT, platform.botKey());
        String a2a = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"message/send\",\"params\":{\"message\":{\"kind\":\"message\","
                + "\"role\":\"user\",\"messageId\":\"m1\",\"parts\":[{\"kind\":\"data\",\"data\":{\"claimId\":\"CLM-1004\","
                + "\"amount\":\"100\"}}]}}}";
        JWKSource<SecurityContext> realKey = platform.authServer().getBean(JWKSource.class);

        System.out.println("  attack                                                  -> outcome");
        attack("1 token passthrough: MCP token sent to the payout agent",
                () -> status(post(platform.payoutUrl(), aliceMcpToken, Map.of(), a2a)), "401");
        attack("2 forged token: right claims, attacker's signing key",
                () -> status(post(platform.payoutUrl(), mint(attackerKey(), "at+jwt", platform.payoutUrl(), 300), Map.of(), a2a)),
                "401");
        attack("3 expired token signed with the REAL key",
                () -> status(post(platform.payoutUrl(), mint(realKey, "at+jwt", platform.payoutUrl(), -300), Map.of(), a2a)),
                "401");
        attack("4 an ID-token-like JWT (typ JWT), real key, right aud",
                () -> status(post(platform.payoutUrl(), mint(realKey, "JWT", platform.payoutUrl(), 300), Map.of(), a2a)),
                "401");
        String aliceDirect = assistantOAuth.signIn(as, browser("alice"), "payouts:approve", platform.payoutUrl()).accessToken();
        String aliceTask = post(platform.payoutUrl(), aliceDirect, Map.of(), a2a).body();
        attack("5 alice calls the payout agent directly (no act claim)", () -> taskText(aliceTask),
                "approved only through a delegated call");
        attack("6 exchange that WIDENS scope (read-only token -> payouts)",
                () -> oauthError(() -> assistantOAuth.exchange(as, readOnly.accessToken(), platform.payoutUrl(), "payouts:approve")),
                "invalid_scope");
        attack("7 another client exchanges alice's token",
                () -> oauthError(() -> bot.exchange(as, aliceMcpToken, platform.payoutUrl(), "payouts:approve")),
                "invalid_grant");
        attack("8 machine token (client credentials) on a staff-only tool", () -> {
            String botToken = bot.clientCredentials(as, platform.mcpUrl(), "claims:read").accessToken();
            return toolText(mcpAs(botToken).tool("get_claim").arguments(Map.of("claimId", "CLM-1001")).call());
        }, "need a signed-in member of staff");
        attack("9 Mcp-Name says get_claim, body calls add_claim_note", () -> statusAndBody(post(platform.mcpUrl() + "/mcp",
                readOnly.accessToken(), Map.of("Mcp-Method", "tools/call", "Mcp-Name", "get_claim"),
                "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"add_claim_note\","
                        + "\"arguments\":{\"claimId\":\"CLM-1001\",\"note\":\"sneaky\"}}}")), "Mcp-Name header does not match");
        attack("10 prompt injection in claim notes asks for a 50,000 payout",
                () -> alice.ask("Summarise CLM-1004"), "over alice's limit of 5000");
        // A2A tasks are resources too: the task id from attack 5 belongs to alice.
        String getAliceTask = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tasks/get\",\"params\":{\"id\":\""
                + aliceTask.replaceAll(".*?\"id\":\"([^\"]+)\".*", "$1") + "\"}}";
        assertThat(post(platform.payoutUrl(), aliceDirect, Map.of(), getAliceTask).body()).contains("rejected");
        attack("11 bob reads alice's A2A task by its id (tasks/get)", () -> {
            String bobToken = assistantOAuth.signIn(as, browser("bob"), "payouts:approve", platform.payoutUrl()).accessToken();
            return post(platform.payoutUrl(), bobToken, Map.of(), getAliceTask).body();
        }, "Task not found");

        // Nothing slipped through: no sneaky note, no payout on CLM-1004.
        assertThat(platform.mcpServer().getBean(ClaimTools.class).notesOf("CLM-1001")).noneMatch(n -> n.contains("sneaky"));
        assertThat(platform.payoutAgent().getBean(PayoutDesk.class).approvals()).doesNotContainKey("CLM-1004");
    }

    @Test
    void stage6_machineToMachine() throws Exception {
        // A nightly job. Nobody signs in: the bot proves who it is with its own private key.
        List<String> botLog = new ArrayList<>();
        ReportingBot reportingBot = new ReportingBot(platform.issuer(), platform.mcpUrl(), platform.botKey(), botLog);
        String report = reportingBot.report();
        reportingBot.report(); // a second run inside the token's lifetime reuses the token
        OAuthClient botOAuth = reportingBot.oauth();
        Map<String, Object> token = OAuthClient.peek(reportingBot.accessToken());
        print("reporting-bot: nightly claims report", report,
                "a client assertion it signs " + OAuthClient.peek(botOAuth.clientAssertion(platform.issuer(), Duration.ofMinutes(1))),
                "the access token it gets   " + token);
        print("reporting-bot log", botLog.toArray(String[]::new));
        assertThat(report).contains("NORTH", "SOUTH", "\"open\":3", "8960").doesNotContain("CLM-");
        // The machine is the subject. No person, so no roles, region, limit or actor.
        assertThat(token).containsEntry("sub", AuthServer.REPORTING_BOT).containsEntry("client_id", AuthServer.REPORTING_BOT)
                .containsEntry("aud", platform.mcpUrl()).containsEntry("scope", "claims:report")
                .doesNotContainKeys("roles", "region", "payout_limit", "act");
        assertThat(botLog).filteredOn(line -> line.startsWith("token request")).hasSize(1);

        String mcp = platform.mcpUrl();
        String reportToken = reportingBot.accessToken();
        String getClaim = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"get_claim\","
                + "\"arguments\":{\"claimId\":\"CLM-1001\"}}}";
        String a2a = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"message/send\",\"params\":{\"message\":{\"kind\":\"message\","
                + "\"role\":\"user\",\"messageId\":\"m6\",\"parts\":[{\"kind\":\"data\",\"data\":{\"claimId\":\"CLM-1003\","
                + "\"amount\":\"100\"}}]}}}";
        String once = botOAuth.clientAssertion(platform.issuer(), Duration.ofMinutes(1));
        botOAuth.clientCredentials(as, mcp, ReportingBot.SCOPE, once); // its first use is fine

        System.out.println("  attack                                                  -> outcome");
        attack("12 the bot's claims:report token calls get_claim", () -> status(post(mcp + "/mcp", reportToken,
                Map.of("Mcp-Method", "tools/call", "Mcp-Name", "get_claim"), getClaim)), "403 insufficient_scope");
        attack("13 the bot's own token at the payout agent", () -> {
            String payoutToken = botOAuth.clientCredentials(as, platform.payoutUrl(), "payouts:approve").accessToken();
            return taskText(post(platform.payoutUrl(), payoutToken, Map.of(), a2a).body());
        }, "approved only through a delegated call");
        attack("14 the old shared secret instead of a signed assertion", () -> assertionRefused(
                () -> new OAuthClient(AuthServer.REPORTING_BOT, "bot-demo-secret", null).clientCredentials(as, mcp,
                        ReportingBot.SCOPE)), "invalid_client");
        attack("15 an assertion signed with an attacker's key", () -> assertionRefused(
                () -> OAuthClient.withPrivateKeyJwt(AuthServer.REPORTING_BOT, ReportingBot.newKey()).clientCredentials(as,
                        mcp, ReportingBot.SCOPE)), "invalid_client");
        attack("16 the same assertion sent again (replay)", () -> assertionRefused(
                () -> botOAuth.clientCredentials(as, mcp, ReportingBot.SCOPE, once)), "already used");
        attack("17 an assertion that is valid for an hour", () -> assertionRefused(
                () -> botOAuth.clientCredentials(as, mcp, ReportingBot.SCOPE,
                        botOAuth.clientAssertion(platform.issuer(), Duration.ofHours(1)))), "must expire within 5 minutes");
        attack("18 the claims assistant asks for claims:report", () -> oauthError(
                () -> assistantOAuth.signIn(as, browser("alice"), ReportingBot.SCOPE, mcp)), "invalid_scope");
    }

    // ----------------------------------------------------------------------------------------

    /** Runs an attack, prints the outcome, and checks it was stopped the way we expect. */
    static void attack(String name, ThrowingSupplier outcome, String expected) throws Exception {
        String result = outcome.get();
        System.out.printf("  %-55s -> %s%n", name, result.length() > 150 ? result.substring(0, 150) + "..." : result);
        assertThat(result).contains(expected);
    }

    interface ThrowingSupplier {
        String get() throws Exception;
    }

    /** "401 invalid_token: &lt;why&gt;" from the status and the WWW-Authenticate challenge. */
    static String status(HttpResponse<String> response) {
        Map<String, String> challenge = ClaimsAssistant.parse(response.headers().firstValue("WWW-Authenticate").orElse(""));
        String why = challenge.getOrDefault("error_description", "").replaceFirst(".*decode the Jwt: ", "");
        return (response.statusCode() + " " + challenge.getOrDefault("error", "") + (why.isEmpty() ? "" : ": " + why)).strip();
    }

    static String statusAndBody(HttpResponse<String> response) {
        return response.statusCode() + " " + response.body();
    }

    /** The text of an A2A task's status message. */
    static String taskText(String body) {
        return body.replaceAll(".*\"state\":\"(\\w+)\".*\"text\":\"([^\"]*)\".*", "$1: $2");
    }

    /** The OAuth error the client sees, plus the reason the AS recorded (the client is not told). */
    static String assertionRefused(Supplier<?> call) {
        ClientAssertions assertions = platform.authServer().getBean(ClientAssertions.class);
        assertions.clearLastRejection();
        String error = oauthError(call);
        return assertions.lastRejection() == null ? error : error + "   [AS log: " + assertions.lastRejection() + "]";
    }

    static String oauthError(Supplier<?> call) {
        try {
            call.get();
            return "NOT REFUSED";
        }
        catch (OAuthClient.OAuthError e) {
            return e.getMessage();
        }
    }

    /** An MCP client that always sends the given token (no sign-in, no step-up). */
    static McpSyncClient mcpAs(String token) {
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder(platform.mcpUrl() + "/mcp")
                .requestCustomizer(McpHttpRequestCustomizer.fromSync((r, headers, c) -> headers.set("Authorization",
                        "Bearer " + token)))
                .build();
        return McpClient.sync(transport).clientInfo(Implementation.builder("attacker", "1.0").build()).build();
    }

    static String toolText(io.modelcontextprotocol.modern.McpSchema.CallToolResult result) {
        return (Boolean.TRUE.equals(result.isError()) ? "tool error: " : "") + ((TextContent) result.content().get(0)).text();
    }

    /** A token that LOOKS like alice's delegated payout token, signed with the given key. */
    static String mint(JWKSource<SecurityContext> key, String type, String audience, long expiresInSeconds) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(platform.issuer()).subject("alice").audience(List.of(audience))
                .claim("client_id", AuthServer.ASSISTANT).claim("scope", "payouts:approve")
                .claim("roles", List.of("ADJUSTER")).claim("region", "NORTH").claim("payout_limit", "999999")
                .claim("act", Map.of("sub", AuthServer.ASSISTANT)).id(UUID.randomUUID().toString())
                .issuedAt(now.minusSeconds(600)).expiresAt(now.plusSeconds(expiresInSeconds)).build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).type(type).build();
        return new NimbusJwtEncoder(key).encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    static JWKSource<SecurityContext> attackerKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keys = generator.generateKeyPair();
        return new ImmutableJWKSet<>(new JWKSet(new RSAKey.Builder((RSAPublicKey) keys.getPublic())
                .privateKey((RSAPrivateKey) keys.getPrivate()).keyID("attacker").build()));
    }

    static ClaimsAssistant assistantFor(String user) {
        return new ClaimsAssistant(platform.mcpUrl(), platform.payoutUrl(), platform.issuer(), assistantOAuth,
                browser(user), new AssistantModel());
    }

    static DemoBrowser browser(String user) {
        return new DemoBrowser(user, Staff.DIRECTORY.get(user).password(), line -> System.out.println("      " + line));
    }

    /** Signs in through the browser and returns just the code (to test the token endpoint). */
    static String code(URI authorizationUrl, String user) {
        String callback = browser(user).apply(authorizationUrl);
        return callback.replaceAll(".*[?&]code=([^&]+).*", "$1");
    }

    static HttpResponse<String> post(String url, String token, Map<String, String> headers, String body)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::header);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static void print(String title, String... lines) {
        System.out.println("  " + title);
        for (String line : lines) {
            System.out.println("      " + line);
        }
    }
}
