package com.learn.secureagents.assistant;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * A small OAuth client: discovery, the authorization-code + PKCE flow, token exchange, and
 * client credentials with a secret or with private_key_jwt. Plain HTTP with {@link RestClient},
 * so every parameter is visible. (In a full Spring app, spring-security-oauth2-client does this.)
 */
public class OAuthClient {

    static final JsonMapper JSON = JsonMapper.builder().build();

    public record ServerMetadata(String issuer, String authorizationEndpoint, String tokenEndpoint,
            List<String> grantTypes, List<String> pkceMethods) {
    }

    public record Tokens(String accessToken, String scope, long expiresIn, String issuedTokenType) {
    }

    /** PKCE (RFC 7636): a one-time secret; only its SHA-256 hash travels through the browser. */
    public record Pkce(String verifier, String challenge) {

        public static Pkce create() {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            try {
                byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
                return new Pkce(verifier, Base64.getUrlEncoder().withoutPadding().encodeToString(hash));
            }
            catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** An OAuth error response, e.g. invalid_grant, invalid_scope, invalid_target. */
    public static class OAuthError extends RuntimeException {

        private final String error;

        OAuthError(String error, String description) {
            super(description == null ? error : error + ": " + description);
            this.error = error;
        }

        public String error() {
            return error;
        }
    }

    private static final RestClient HTTP = RestClient.create();

    private final String clientId;
    private final String clientSecret;   // client_secret_basic, or
    private final RSAKey signingKey;     // private_key_jwt (RFC 7523)
    private final String redirectUri;

    /** A client that authenticates with a secret (HTTP Basic). */
    public OAuthClient(String clientId, String clientSecret, String redirectUri) {
        this(clientId, clientSecret, null, redirectUri);
    }

    private OAuthClient(String clientId, String clientSecret, RSAKey signingKey, String redirectUri) {
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.signingKey = signingKey;
        this.redirectUri = redirectUri;
    }

    /** A machine client that proves who it is by signing a short JWT with its own private key. */
    public static OAuthClient withPrivateKeyJwt(String clientId, RSAKey privateKey) {
        return new OAuthClient(clientId, null, privateKey, null);
    }

    /**
     * The client assertion: "I am clientId, talking to this AS, right now, once". Signed with
     * our private key; the AS checks it with the public key registered for us.
     */
    public String clientAssertion(String issuer, Duration lifetime) {
        Instant now = Instant.now();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(clientId).subject(clientId).audience(issuer)
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plus(lifetime)))
                .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
                    claims);
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        }
        catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> getJson(String url) {
        return HTTP.get().uri(url).retrieve().body(Map.class);
    }

    /** RFC 8414 metadata. The issuer inside must equal the one we asked (mix-up attack defence). */
    @SuppressWarnings("unchecked")
    public static ServerMetadata discover(String issuer) {
        Map<String, Object> m = getJson(issuer + "/.well-known/oauth-authorization-server");
        if (!issuer.equals(m.get("issuer"))) {
            throw new SecurityException("metadata issuer " + m.get("issuer") + " is not " + issuer);
        }
        return new ServerMetadata(issuer, (String) m.get("authorization_endpoint"), (String) m.get("token_endpoint"),
                (List<String>) m.get("grant_types_supported"), (List<String>) m.get("code_challenge_methods_supported"));
    }

    /** Where to send the user's browser. {@code resource} says which server the token is for. */
    public URI authorizationUrl(ServerMetadata as, String scopes, String resource, Pkce pkce, String state) {
        return UriComponentsBuilder.fromUriString(as.authorizationEndpoint())
                .queryParam("response_type", "code")
                .queryParam("client_id", clientId)
                .queryParam("redirect_uri", redirectUri)
                .queryParam("scope", scopes)
                .queryParam("state", state)
                .queryParam("code_challenge", pkce.challenge())
                .queryParam("code_challenge_method", "S256")
                .queryParam("resource", resource)
                .encode().build().toUri();
    }

    /**
     * The whole authorization-code flow: send the browser to the AS, check {@code state} on the
     * way back (it ties the redirect to THIS sign-in), then redeem the code with the PKCE verifier.
     */
    private static String decode(String value) {
        return value == null ? null : java.net.URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    public Tokens signIn(ServerMetadata as, Function<URI, String> browser, String scopes, String resource) {
        Pkce pkce = Pkce.create();
        String state = UUID.randomUUID().toString();
        MultiValueMap<String, String> back = UriComponentsBuilder
                .fromUriString(browser.apply(authorizationUrl(as, scopes, resource, pkce, state)))
                .build(true).getQueryParams(); // still encoded: decoded below, one value at a time
        if (back.containsKey("error")) {
            throw new OAuthError(back.getFirst("error"), decode(back.getFirst("error_description")));
        }
        if (!state.equals(back.getFirst("state"))) {
            throw new SecurityException("state mismatch: this redirect is not from our sign-in");
        }
        return redeemCode(as, decode(back.getFirst("code")), pkce.verifier(), resource);
    }

    /** Code + PKCE verifier (+ client secret) -&gt; access token for {@code resource}. */
    public Tokens redeemCode(ServerMetadata as, String code, String verifier, String resource) {
        return post(as, Map.of("grant_type", "authorization_code", "code", code, "redirect_uri", redirectUri,
                "code_verifier", verifier, "resource", resource));
    }

    /** RFC 8693: swap the user's token for a narrower one addressed to another resource. */
    public Tokens exchange(ServerMetadata as, String subjectToken, String resource, String scope) {
        return post(as, Map.of("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange",
                "subject_token", subjectToken,
                "subject_token_type", "urn:ietf:params:oauth:token-type:access_token",
                "resource", resource, "scope", scope));
    }

    /** A machine's own token: no user involved. */
    public Tokens clientCredentials(ServerMetadata as, String resource, String scope) {
        return post(as, Map.of("grant_type", "client_credentials", "resource", resource, "scope", scope));
    }

    /** The same, sending THIS client assertion (the tests use it to replay one). */
    public Tokens clientCredentials(ServerMetadata as, String resource, String scope, String assertion) {
        return post(as, Map.of("grant_type", "client_credentials", "resource", resource, "scope", scope), assertion);
    }

    private Tokens post(ServerMetadata as, Map<String, String> params) {
        return post(as, params, signingKey == null ? null : clientAssertion(as.issuer(), Duration.ofMinutes(1)));
    }

    @SuppressWarnings("unchecked")
    private Tokens post(ServerMetadata as, Map<String, String> params, String assertion) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        params.forEach(form::add);
        if (assertion != null) { // private_key_jwt: the proof travels in the form, no Authorization header
            form.add("client_id", clientId);
            form.add("client_assertion_type", "urn:ietf:params:oauth:client-assertion-type:jwt-bearer");
            form.add("client_assertion", assertion);
        }
        Map<String, Object> body = HTTP.post().uri(as.tokenEndpoint())
                .headers(h -> {
                    if (assertion == null) {
                        h.setBasicAuth(clientId, clientSecret);
                    }
                })
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .onStatus(HttpStatusCode::isError, (request, response) -> {
                    Map<String, Object> error = JSON.readValue(response.getBody(), Map.class);
                    throw new OAuthError((String) error.get("error"), (String) error.get("error_description"));
                })
                .body(Map.class);
        return new Tokens((String) body.get("access_token"), (String) body.get("scope"),
                ((Number) body.get("expires_in")).longValue(), (String) body.get("issued_token_type"));
    }

    /** The token's claims, for PRINTING only: this does not verify anything. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> peek(String jwt) {
        String payload = jwt.split("\\.")[1];
        return JSON.readValue(Base64.getUrlDecoder().decode(payload), Map.class);
    }
}
