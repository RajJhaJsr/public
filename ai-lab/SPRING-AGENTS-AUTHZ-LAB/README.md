# claimdesk-secure-agents

Production-style authentication and authorization for **MCP** and **A2A**, with Spring AI 2.1 and
Spring Security 7.2 (Spring Boot 4.2, Java 21). This follows on from `claimdesk-learning`, using
the same ClaimDesk domain and a mock model, so it needs no API keys.

Three Spring Boot apps run in **one JVM** on random localhost ports, talking real HTTP:

| App | Package | Role |
|---|---|---|
| Authorization server | `authserver` | Signs users in (code + PKCE), issues RFC 9068 JWTs bound to one resource, token exchange, machine sign-in with `private_key_jwt` (replay and lifetime checked) |
| Claims MCP server | `mcpserver` | MCP tools at `/mcp`. OAuth resource server with protected resource metadata, per-tool scopes and step-up, region and role checks in staff tools, an aggregates-only report tool for machines |
| Payout agent | `payoutagent` | A2A agent on the Spring AI Community `spring-ai-a2a` starter. Public agent card, accepts only exchanged tokens; payout limit and idempotency in code; tasks readable only by their owner |
| Claims assistant | `assistant` | Spring AI `ChatClient` + MCP client (bearer + 401/403 handling) + A2A tool (token exchange, then the official a2a-java client) |
| Reporting bot | `reportingbot` | A job with no user: client credentials, proving itself with its own key, calling the one MCP tool machines may use |

```
mvn test                                     # the walkthrough: 6 stages, ~15 s
mvn test -Dtest=SecureAgentsTest#stage5*     # one stage
```

To poke at the servers with curl or a browser, run `Platform.main`.

Read [docs/secure-agents.md](docs/secure-agents.md): concepts, stage-by-stage output,
breakpoints, experiments, and what production would add.

Standards used: OAuth 2.1 (authorization code + PKCE, RFC 7636), RFC 8414 (AS metadata),
RFC 9728 (protected resource metadata), RFC 8707 (resource indicators), RFC 9068 (JWT access
tokens), RFC 8693 (token exchange), RFC 7523 (`private_key_jwt` client authentication), RFC 6750 (bearer tokens and `WWW-Authenticate`), the MCP
authorization model, and A2A 1.0 agent card `securitySchemes` / `securityRequirements`
(the server also answers A2A 0.3 clients).

Libraries: Spring AI 2.1, Spring Security 7.2 (with its authorization server), the MCP Java SDK,
`org.springaicommunity:spring-ai-a2a-server-autoconfigure` 0.4.0 and
`org.a2aproject.sdk:a2a-java-sdk-client` 1.4.0.Final. The A2A starter targets Spring AI 2.0 /
Boot 4.1. Three small fixes that make it work here are explained in
`payoutagent/A2aLibraryFixes`.

Demo credentials (in `Staff` and `AuthServer`) are for local runs only.
