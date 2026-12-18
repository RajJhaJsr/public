package com.learn.secureagents.authserver;

import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.RSAKey;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoderFactory;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.authorization.authentication.JwtClientAssertionAuthenticationProvider;
import org.springframework.security.oauth2.server.authorization.authentication.JwtClientAssertionDecoderFactory;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

/**
 * How the authorization server checks a machine client's {@code private_key_jwt} assertion
 * (RFC 7523): a short JWT the client signs with ITS OWN private key, instead of sending a secret.
 * <pre>
 *  signature   verified with the public key registered for this client (no shared secret)
 *  iss, sub    = the client id          \
 *  aud         = this AS                  } Spring's default checks
 *  exp         present and not passed    /
 *  lifetime    at most 5 minutes          \ added here: Spring does not
 *  jti         never seen before          / stop a captured assertion being replayed
 * </pre>
 * Spring's own factory fetches the key from a JWK Set URL that the client hosts. A back-office
 * job usually hosts nothing, so here the client's public key is registered with the AS
 * (setting {@link #PUBLIC_JWK}), as many identity providers let you upload a key or certificate.
 */
public class ClientAssertions implements JwtDecoderFactory<RegisteredClient> {

    /** ClientSettings key: the client's public key, as a JWK (JSON). */
    public static final String PUBLIC_JWK = "claimdesk.client-public-jwk";

    static final Duration MAX_LIFETIME = Duration.ofMinutes(5);

    private final Map<String, JwtDecoder> decoders = new ConcurrentHashMap<>();
    private final Map<String, Instant> usedIds = new ConcurrentHashMap<>(); // jti -> exp (demo: in memory)
    private volatile String lastRejection;

    @Override
    public JwtDecoder createDecoder(RegisteredClient client) {
        return decoders.computeIfAbsent(client.getId(), id -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey(client))
                    .signatureAlgorithm(SignatureAlgorithm.RS256).build();
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtClientAssertionDecoderFactory.DEFAULT_JWT_VALIDATOR_FACTORY.apply(client),
                    shortLived(), usedOnce()));
            // The client only ever hears "invalid_client" (no hints for an attacker). The reason
            // goes to the AS's own record, which production would send to its audit log.
            return assertion -> {
                try {
                    return decoder.decode(assertion);
                }
                catch (JwtException e) {
                    lastRejection = client.getClientId() + ": " + e.getMessage().replaceFirst(".*decode the Jwt: ", "");
                    throw e;
                }
            };
        });
    }

    /** Why the last client assertion was refused (for the walkthrough). */
    public String lastRejection() {
        return lastRejection;
    }

    /** Forget the last reason, so the next one shown is new. */
    public void clearLastRejection() {
        lastRejection = null;
    }

    /** Plugs this factory into Spring's private_key_jwt provider. */
    void useFor(List<AuthenticationProvider> providers) {
        providers.stream().filter(JwtClientAssertionAuthenticationProvider.class::isInstance)
                .forEach(p -> ((JwtClientAssertionAuthenticationProvider) p).setJwtDecoderFactory(this));
    }

    private static java.security.interfaces.RSAPublicKey publicKey(RegisteredClient client) {
        Object jwk = client.getClientSettings().getSetting(PUBLIC_JWK);
        if (jwk == null) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT,
                    "no public key registered for " + client.getClientId(), null));
        }
        try {
            return RSAKey.parse(jwk.toString()).toRSAPublicKey();
        }
        catch (ParseException | JOSEException e) {
            throw new IllegalStateException("bad public key registered for " + client.getClientId(), e);
        }
    }

    /** A long-lived assertion is as good as a password; keep them short. */
    private static OAuth2TokenValidator<Jwt> shortLived() {
        return jwt -> jwt.getExpiresAt() != null && jwt.getExpiresAt().isBefore(Instant.now().plus(MAX_LIFETIME))
                ? OAuth2TokenValidatorResult.success()
                : failure("client assertion must expire within " + MAX_LIFETIME.toMinutes() + " minutes");
    }

    /** Each assertion works once. Remember ids until they expire anyway (RFC 7523, section 3). */
    private OAuth2TokenValidator<Jwt> usedOnce() {
        return jwt -> {
            usedIds.values().removeIf(exp -> exp.isBefore(Instant.now().minus(Duration.ofMinutes(1))));
            String jti = jwt.getId();
            if (jti == null) {
                return failure("client assertion has no jti");
            }
            return usedIds.putIfAbsent(jti, jwt.getExpiresAt()) == null ? OAuth2TokenValidatorResult.success()
                    : failure("client assertion already used (jti seen before)");
        };
    }

    private static OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_CLIENT, description, null));
    }
}
