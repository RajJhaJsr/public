package com.learn.secureagents.shared;

import java.util.List;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * The bearer-token setup BOTH resource servers share (the MCP server and the payout agent).
 * <pre>
 *  request --&gt; Authorization: Bearer eyJ...
 *     1. signature   checked against the AS's public keys (fetched from /oauth2/jwks, cached)
 *     2. typ         must be "at+jwt": an access token, not an ID token     (RFC 9068)
 *     3. iss         must be OUR authorization server
 *     4. aud         must be THIS server's resource URL: a token minted for  (RFC 8707)
 *                    another server is rejected even though it is genuine
 *     5. exp/iat/jti/sub/client_id present and in date
 *  then scopes become authorities "SCOPE_claims:read", ... for the URL rules.
 * </pre>
 * No token: 401 with {@code WWW-Authenticate: Bearer resource_metadata="..."}, which tells an
 * MCP client where to discover the authorization server (RFC 9728).
 */
public final class ResourceServerSecurity {

    private ResourceServerSecurity() {
    }

    /**
     * A decoder that accepts only access tokens from {@code issuer} for {@code audience}.
     * Spring Security 7.2's {@code createAtJwtValidator()} is the RFC 9068 profile: it requires
     * typ, exp, iat, jti, sub and client_id; we add the issuer and audience checks.
     */
    public static JwtDecoder jwtDecoder(String issuer, String audience) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(issuer + "/oauth2/jwks").build();
        decoder.setJwtValidator(JwtValidators.createAtJwtValidator()
                .issuer(issuer)
                .audience(audience)
                .build());
        return decoder;
    }

    /**
     * Stateless bearer-token API: no session, no cookies, so no CSRF to defend against. Also
     * publishes the protected resource metadata at {@code /.well-known/oauth-protected-resource}.
     * The caller adds its own {@code authorizeHttpRequests} rules.
     */
    public static HttpSecurity apply(HttpSecurity http, JwtDecoder decoder, String issuer, String resource,
            String resourceName, List<String> scopes) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.decoder(decoder))
                        .protectedResourceMetadata(prm -> prm.protectedResourceMetadataCustomizer(m -> m
                                // Set explicitly: never derive our identity from the Host header.
                                .resource(resource)
                                .tlsClientCertificateBoundAccessTokens(false) // we do not bind tokens to mTLS certs
                                .authorizationServer(issuer)
                                .resourceName(resourceName)
                                .scopes(s -> s.addAll(scopes)))));
    }
}
