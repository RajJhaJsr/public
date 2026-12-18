package com.learn.secureagents.authserver;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

/**
 * The staff directory: who exists, their password, and what each PERSON may do.
 * <p>
 * The authorization server copies roles, region and payout limit into every token it mints, so
 * the resource servers can decide without calling back. In production this is your identity
 * provider (Entra ID, Okta, Keycloak, ...) and passwords never live in code.
 */
public record Staff(String username, String password, Set<String> roles, String region, BigDecimal payoutLimit) {

    public static final Map<String, Staff> DIRECTORY = Map.of(
            // An adjuster in the NORTH region who may approve payouts up to 5,000.
            "alice", new Staff("alice", "alice-demo-password", Set.of("ADJUSTER"), "NORTH", new BigDecimal("5000")),
            // A call-centre agent in the SOUTH region: may read claims, may not change or pay them.
            "bob", new Staff("bob", "bob-demo-password", Set.of("CALL_CENTRE"), "SOUTH", BigDecimal.ZERO));

    /** Spring Security's login form checks passwords against this (hashed with the encoder). */
    static UserDetailsService users(PasswordEncoder encoder) {
        InMemoryUserDetailsManager users = new InMemoryUserDetailsManager();
        DIRECTORY.values().forEach(s -> users.createUser(User.withUsername(s.username())
                .password(encoder.encode(s.password()))
                .roles(s.roles().toArray(String[]::new))
                .build()));
        return users;
    }
}
