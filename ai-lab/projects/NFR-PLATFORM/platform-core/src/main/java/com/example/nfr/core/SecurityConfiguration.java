package com.example.nfr.core;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfiguration {
  @Bean
  SecurityFilterChain security(HttpSecurity http) throws Exception {
    return http.csrf(c -> c.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers("/actuator/health", "/actuator/health/**")
                    .permitAll()
                    .requestMatchers("/actuator/**")
                    .hasAuthority("SCOPE_operate")
                    .requestMatchers("/mcp", "/mcp/**")
                    .hasAuthority("SCOPE_policy.read")
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(o -> o.jwt(j -> {}))
        .build();
  }

  @Bean
  JwtDecoder jwtDecoder(
      @Value("${nfr.auth.mode:hmac}") String mode,
      @Value("${nfr.auth.secret:}") String secret,
      @Value("${nfr.auth.issuer:nfr-local}") String issuer,
      @Value("${nfr.auth.audience:nfr-platform}") String audience) {
    NimbusJwtDecoder decoder;
    if (mode.equals("hmac")) {
      if (secret.getBytes(StandardCharsets.UTF_8).length < 32)
        throw new IllegalStateException(
            "NFR_AUTH_SECRET must contain at least 32 bytes; use OIDC for deployment");
      decoder =
          NimbusJwtDecoder.withSecretKey(
                  new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
              .macAlgorithm(MacAlgorithm.HS256)
              .build();
    } else if (mode.equals("oidc")) decoder = JwtDecoders.fromIssuerLocation(issuer);
    else throw new IllegalStateException("Unsupported auth mode");
    var claims =
        (OAuth2TokenValidator<Jwt>)
            (jwt) -> {
              String tenant = jwt.getClaimAsString("tenant");
              if (jwt.getAudience().contains(audience)
                  && tenant != null
                  && tenant.matches("[A-Za-z0-9_-]{1,64}")
                  && jwt.getSubject() != null) return OAuth2TokenValidatorResult.success();
              return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
            };
    decoder.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer), claims));
    return decoder;
  }

  public static Types.Identity identity(Jwt jwt) {
    String scope = jwt.getClaimAsString("scope");
    return new Types.Identity(
        jwt.getClaimAsString("tenant"),
        jwt.getSubject(),
        scope == null ? Set.of() : Set.of(scope.split(" +")));
  }
}
