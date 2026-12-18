package com.learn.secureagents.authserver;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;

import org.springframework.beans.factory.annotation.Value;
import org.springaicommunity.a2a.server.autoconfigure.A2AServerAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;

/**
 * The OAuth 2.1 authorization server (Spring Security 7.2 has it built in). It is the ONLY
 * place that sees passwords and the only one holding the signing key; everyone else trusts its
 * public keys at {@code /oauth2/jwks}.
 * <pre>
 *  /.well-known/oauth-authorization-server   metadata: endpoints, grants, PKCE methods (RFC 8414)
 *  /oauth2/authorize                         user signs in here (form login), gets a code
 *  /oauth2/token                             code + PKCE verifier -&gt; token; token exchange
 *  /oauth2/jwks                              public keys to verify tokens
 * </pre>
 */
@SpringBootApplication(exclude = A2AServerAutoConfiguration.class) // this app is not an A2A agent
public class AuthServer {

    public static final String ASSISTANT = "claims-assistant";
    public static final String ASSISTANT_SECRET = "assistant-demo-secret";
    public static final String REDIRECT_URI = "http://127.0.0.1:8080/callback"; // loopback (RFC 8252)
    public static final String REPORTING_BOT = "reporting-bot";

    /**
     * @param botPublicJwk the reporting bot's PUBLIC key (JWK JSON). The bot keeps the private
     *                     half; the AS only ever needs the public one.
     */
    public static ConfigurableApplicationContext start(int port, String mcpUrl, String payoutUrl, String botPublicJwk) {
        return new SpringApplicationBuilder(AuthServer.class).properties(
                "server.port=" + port,
                "spring.main.banner-mode=off",
                "logging.level.root=WARN",
                "spring.application.name=auth-server",
                "claimdesk.issuer=http://localhost:" + port,
                "claimdesk.mcp-url=" + mcpUrl,
                "claimdesk.payout-url=" + payoutUrl,
                "claimdesk.bot-public-jwk=" + botPublicJwk).run();
    }

    /** Chain 1: the OAuth endpoints. A browser that is not signed in is sent to the login page. */
    @Bean
    @Order(1)
    SecurityFilterChain authorizationServerEndpoints(HttpSecurity http, ClientAssertions clientAssertions)
            throws Exception {
        http.oauth2AuthorizationServer(as -> {
                    http.securityMatcher(as.getEndpointsMatcher());
                    // private_key_jwt: verify machine clients' signed assertions our way (see ClientAssertions)
                    as.clientAuthentication(c -> c.authenticationProviders(clientAssertions::useFor));
                })
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
                        new LoginUrlAuthenticationEntryPoint("/login"), new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));
        return http.build();
    }

    /** Chain 2: everything else is the login form (with CSRF protection: it uses a cookie session). */
    @Bean
    @Order(2)
    SecurityFilterChain loginForm(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(a -> a.anyRequest().authenticated()).formLogin(Customizer.withDefaults());
        return http.build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder(); // bcrypt by default
    }

    @Bean
    UserDetailsService users(PasswordEncoder encoder) {
        return Staff.users(encoder);
    }

    /** Which apps may ask for tokens, how they prove who they are, and for which resources. */
    @Bean
    RegisteredClientRepository clients(PasswordEncoder encoder, @Value("${claimdesk.mcp-url}") String mcpUrl,
            @Value("${claimdesk.payout-url}") String payoutUrl, @Value("${claimdesk.bot-public-jwk}") String botPublicJwk) {
        TokenSettings shortLived = TokenSettings.builder().accessTokenTimeToLive(Duration.ofMinutes(5)).build();
        RegisteredClient assistant = RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId(ASSISTANT)
                .clientSecret(encoder.encode(ASSISTANT_SECRET))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE) // a person signs in
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)     // act for them downstream
                .redirectUri(REDIRECT_URI)
                .scope("claims:read").scope("claims:write").scope("payouts:approve")
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)                  // PKCE is mandatory in OAuth 2.1
                        .requireAuthorizationConsent(false)     // first-party app: no consent screen
                        .setting(TokenClaims.ALLOWED_RESOURCES, Set.of(mcpUrl, payoutUrl))
                        .build())
                .tokenSettings(shortLived)
                .build();
        // A back-office job: its own identity (client credentials), no person behind it.
        // It proves who it is with a JWT signed by its own private key (private_key_jwt), so
        // there is no shared secret to leak. It is also registered for token exchange, to show
        // that it still cannot exchange alice's token, and for claims:read and payouts:approve,
        // to show that the servers refuse machines for those anyway.
        RegisteredClient bot = RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId(REPORTING_BOT)
                .clientAuthenticationMethod(ClientAuthenticationMethod.PRIVATE_KEY_JWT)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .authorizationGrantType(AuthorizationGrantType.TOKEN_EXCHANGE)
                .scope("claims:report").scope("claims:read").scope("payouts:approve")
                .clientSettings(ClientSettings.builder()
                        .tokenEndpointAuthenticationSigningAlgorithm(SignatureAlgorithm.RS256)
                        .setting(ClientAssertions.PUBLIC_JWK, botPublicJwk)
                        .setting(TokenClaims.ALLOWED_RESOURCES, Set.of(mcpUrl, payoutUrl)).build())
                .tokenSettings(shortLived)
                .build();
        return new InMemoryRegisteredClientRepository(assistant, bot);
    }

    @Bean
    ClientAssertions clientAssertions() {
        return new ClientAssertions();
    }

    @Bean
    TokenClaims tokenClaims() {
        return new TokenClaims();
    }

    /** The signing key. Generated at start-up here; in production from a KMS/HSM, and rotated. */
    @Bean
    JWKSource<SecurityContext> jwkSource() throws NoSuchAlgorithmException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keys = generator.generateKeyPair();
        RSAKey key = new RSAKey.Builder((RSAPublicKey) keys.getPublic())
                .privateKey((RSAPrivateKey) keys.getPrivate())
                .keyID(UUID.randomUUID().toString())
                .build();
        return new ImmutableJWKSet<>(new JWKSet(key));
    }

    @Bean
    AuthorizationServerSettings settings(@Value("${claimdesk.issuer}") String issuer) {
        return AuthorizationServerSettings.builder().issuer(issuer).build();
    }
}
