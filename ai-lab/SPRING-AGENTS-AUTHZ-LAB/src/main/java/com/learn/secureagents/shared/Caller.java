package com.learn.secureagents.shared;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Who is calling, as PROVEN by a validated access token.
 * <p>
 * Every authorization decision in the MCP server and the payout agent reads this record and
 * nothing else. In particular never a user id, role or amount limit that arrives in a tool
 * argument or a prompt: the model writes those, and the model can be talked into anything.
 *
 * @param user        the person ({@code sub}); for a machine token, the client id
 * @param roles       what the PERSON may do (from the staff directory, put in the token by the AS)
 * @param region      the claims region the person works on; null for machines
 * @param payoutLimit the most this person may approve; zero if none
 * @param scopes      what the person let THIS APP do for them (consent / delegation)
 * @param clientId    the app the token was issued to (RFC 9068 {@code client_id})
 * @param actor       who is acting for the user ({@code act.sub}, RFC 8693); null if nobody
 */
public record Caller(String user, Set<String> roles, String region, BigDecimal payoutLimit,
        Set<String> scopes, String clientId, String actor) {

    public static Caller from(Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList("roles");
        String scope = jwt.getClaimAsString("scope");
        Object limit = jwt.getClaim("payout_limit");
        Map<String, Object> act = jwt.getClaimAsMap("act");
        return new Caller(
                jwt.getSubject(),
                roles == null ? Set.of() : Set.copyOf(roles),
                jwt.getClaimAsString("region"),
                limit == null ? BigDecimal.ZERO : new BigDecimal(limit.toString()),
                scope == null ? Set.of() : Set.of(scope.split(" ")),
                jwt.getClaimAsString("client_id"),
                act == null ? null : (String) act.get("sub"));
    }

    /** True for a signed-in member of staff; false for a machine (client credentials) token. */
    public boolean isPerson() {
        return region != null;
    }

    public boolean hasRole(String role) {
        return roles.contains(role);
    }

    @Override
    public String toString() {
        return user + roles + (region == null ? "" : "@" + region) + (actor == null ? "" : " via " + actor);
    }
}
