package com.learn.secureagents.authserver;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.server.authorization.OAuth2Authorization;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2AuthorizationGrantAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2TokenExchangeAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;

/**
 * Shapes every access token the authorization server signs. Four rules, each a standard:
 * <pre>
 *  1. typ = "at+jwt", client_id claim        RFC 9068  JWT access token profile
 *  2. aud = the ONE resource asked for       RFC 8707  resource indicators; must be on the
 *                                                       client's allow-list, else invalid_target
 *  3. roles, region, payout_limit             what the PERSON may do (staff directory)
 *  4. token exchange only NARROWS:            RFC 8693  same client, scopes a subset of the
 *     act = { sub: the app acting }                    user's, and the token records the actor
 * </pre>
 * Spring Security's authorization server does token exchange, PKCE and signing; it does not
 * put resources in {@code aud} or add {@code act}. Those two are this class.
 */
public class TokenClaims implements OAuth2TokenCustomizer<JwtEncodingContext> {

    /** ClientSettings key: the resources (audiences) this client may ask tokens for. */
    public static final String ALLOWED_RESOURCES = "claimdesk.allowed-resources";

    @Override
    public void customize(JwtEncodingContext context) {
        if (!OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType())) {
            return;
        }
        RegisteredClient client = context.getRegisteredClient();
        context.getJwsHeader().type("at+jwt");
        context.getClaims().claim("client_id", client.getClientId());
        // RFC 9068: scope is ONE space-separated string (Spring would otherwise write a JSON array).
        context.getClaims().claim("scope", String.join(" ", context.getAuthorizedScopes()));
        context.getClaims().audience(List.of(resourceFor(context, client)));

        Staff staff = Staff.DIRECTORY.get(context.getPrincipal().getName());
        if (staff != null) { // a person; client-credentials tokens are machines and get none of this
            context.getClaims().claim("roles", List.copyOf(staff.roles()));
            context.getClaims().claim("region", staff.region());
            context.getClaims().claim("payout_limit", staff.payoutLimit().toPlainString());
        }
        if (AuthorizationGrantType.TOKEN_EXCHANGE.equals(context.getAuthorizationGrantType())) {
            delegation(context, client);
        }
    }

    /** RFC 8707: exactly one resource, and only one this client is registered for. */
    private static String resourceFor(JwtEncodingContext context, RegisteredClient client) {
        Authentication grant = context.getAuthorizationGrant();
        Set<String> asked = Set.of();
        if (grant instanceof OAuth2TokenExchangeAuthenticationToken exchange) {
            asked = exchange.getResources();
        }
        else if (grant instanceof OAuth2AuthorizationGrantAuthenticationToken g
                && g.getAdditionalParameters().get("resource") instanceof String resource) {
            asked = Set.of(resource);
        }
        Set<String> allowed = client.getClientSettings().getSetting(ALLOWED_RESOURCES);
        if (asked.size() != 1 || allowed == null || !allowed.containsAll(asked)) {
            throw error("invalid_target", "ask for exactly one resource this client may use, got " + asked);
        }
        return asked.iterator().next();
    }

    /**
     * Rules for token exchange (RFC 8693). Spring checks the subject token is genuine and live
     * and the scopes are registered for the client; we add what a delegation chain needs.
     */
    private static void delegation(JwtEncodingContext context, RegisteredClient client) {
        OAuth2Authorization subject = context.getAuthorization();
        // Only the app the user signed in to may act for them: a token stolen by, or leaked to,
        // another registered client cannot be exchanged.
        if (subject == null || !client.getId().equals(subject.getRegisteredClientId())) {
            throw error(OAuth2ErrorCodes.INVALID_GRANT, "subject token was issued to another client");
        }
        // A delegated token may do LESS than the user's token, never more.
        if (!subject.getAuthorizedScopes().containsAll(context.getAuthorizedScopes())) {
            throw error(OAuth2ErrorCodes.INVALID_SCOPE,
                    "asked " + context.getAuthorizedScopes() + " but the user only granted " + subject.getAuthorizedScopes());
        }
        Map<String, Object> act = new LinkedHashMap<>();
        act.put("sub", client.getClientId());
        // If the subject token was itself delegated, keep the earlier actor nested inside.
        OAuth2Authorization.Token<OAuth2AccessToken> previous = subject.getAccessToken();
        if (previous != null && previous.getClaims() != null && previous.getClaims().get("act") != null) {
            act.put("act", previous.getClaims().get("act"));
        }
        context.getClaims().claim("act", act);
    }

    private static OAuth2AuthenticationException error(String code, String description) {
        return new OAuth2AuthenticationException(new OAuth2Error(code, description, null));
    }
}
