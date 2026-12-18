package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;
import java.util.stream.Collectors;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class SecurityConfig {
  @Bean
  SecurityFilterChain security(HttpSecurity http, Environment env) throws Exception {
    boolean demo = env.getProperty("copilot.mode", "live").equals("fixture");
    http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers("/", "/index.html", "/app.js", "/style.css", "/actuator/health")
                    .permitAll()
                    .requestMatchers("/actuator/**")
                    .hasRole("ADMIN")
                    .anyRequest()
                    .authenticated())
        .csrf(c -> c.disable());
    if (demo) http.httpBasic(b -> {});
    else
      http.oauth2ResourceServer(
          o ->
              o.jwt(
                  j ->
                      j.jwtAuthenticationConverter(
                          jwt -> {
                            var roles = jwt.getClaimAsStringList("roles");
                            var authorities =
                                (roles == null ? List.<String>of() : roles)
                                    .stream()
                                        .filter(
                                            Set.of(
                                                    "ANALYST",
                                                    "REVIEWER",
                                                    "INGEST",
                                                    "APPROVER",
                                                    "ADMIN")
                                                ::contains)
                                        .map(
                                            r ->
                                                new org.springframework.security.core.authority
                                                    .SimpleGrantedAuthority("ROLE_" + r))
                                        .toList();
                            return new org.springframework.security.oauth2.server.resource
                                .authentication.JwtAuthenticationToken(jwt, authorities);
                          })));
    http.headers(
        h ->
            h.contentSecurityPolicy(
                c ->
                    c.policyDirectives(
                        "default-src 'self'; script-src 'self'; style-src 'self'; connect-src"
                            + " 'self'; frame-ancestors 'none'; base-uri 'none'")));
    return http.build();
  }

  @Bean
  @Profile("demo")
  UserDetailsService demoUsers(Environment e) {
    PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    String password = e.getProperty("copilot.demo-password", "local-demo-only");
    return new InMemoryUserDetailsManager(
        User.withUsername("analyst").password(encoder.encode(password)).roles("ANALYST").build(),
        User.withUsername("reviewer")
            .password(encoder.encode(password))
            .roles("REVIEWER", "ANALYST")
            .build(),
        User.withUsername("admin")
            .password(encoder.encode(password))
            .roles("ADMIN", "INGEST", "APPROVER", "REVIEWER", "ANALYST")
            .build(),
        User.withUsername("restricted")
            .password(encoder.encode(password))
            .roles("ANALYST")
            .build());
  }

  @Bean
  @Profile("!demo")
  JwtDecoder decoder(Environment e) {
    var decoder =
        JwtDecoders.<NimbusJwtDecoder>fromIssuerLocation(e.getRequiredProperty("copilot.issuer"));
    String audience = e.getRequiredProperty("copilot.audience");
    decoder.setJwtValidator(
        new org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(e.getRequiredProperty("copilot.issuer")),
            jwt ->
                jwt.getAudience().contains(audience)
                    ? org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success()
                    : org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.failure(
                        new org.springframework.security.oauth2.core.OAuth2Error(
                            "invalid_token"))));
    return decoder;
  }

  public static Actor actor(Authentication auth) {
    require(auth != null && auth.isAuthenticated(), "ACCESS_DENIED");
    String tenant = auth.getPrincipal() instanceof Jwt j ? j.getClaimAsString("tenant") : "demo";
    return new Actor(
        tenant,
        auth.getName(),
        auth.getAuthorities().stream()
            .map(a -> a.getAuthority().replace("ROLE_", ""))
            .collect(Collectors.toSet()));
  }
}
