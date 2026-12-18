package com.learn.secureagents.mcpserver;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.server.HmacRequestStateCodec;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;

import org.springframework.ai.mcp.modern.InMemorySyncToolRepository;
import org.springframework.ai.mcp.modern.McpModernToolUtils;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcModernServerTransport;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.beans.factory.annotation.Value;
import org.springaicommunity.a2a.server.autoconfigure.A2AServerAutoConfiguration;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerJwtAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import com.learn.secureagents.shared.Caller;
import com.learn.secureagents.shared.ResourceServerSecurity;

/**
 * The claims MCP server: an MCP server (Streamable HTTP at {@code /mcp}) that is also an OAuth
 * resource server. Three layers, outermost first:
 * <pre>
 *  1. token      valid, ours, for THIS server (aud)            else 401 + resource_metadata
 *  2. scope      one scope per tool (TOOL_SCOPES), read from   else 403 insufficient_scope,
 *                the Mcp-Name header                                scope="..." (step-up)
 *  3. person     region and role, inside the staff tools        else a tool error
 *                (claims_report alone also accepts a machine)
 * </pre>
 * Layer 2 can trust {@code Mcp-Name} because the Spring AI transport rejects a request whose
 * {@code Mcp-Method}/{@code Mcp-Name} headers do not match its JSON body.
 */
@SpringBootApplication(exclude = { OAuth2AuthorizationServerAutoConfiguration.class,
        OAuth2AuthorizationServerJwtAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class,
        A2AServerAutoConfiguration.class })
public class ClaimsMcpServer {

    /**
     * The scope each tool needs. One map drives both the rule and the 403 challenge. Staff tools
     * need claims:read (or :write); the report, which machines may call, needs claims:report.
     */
    static final Map<String, String> TOOL_SCOPES = Map.of(
            "get_claim", "claims:read",
            "list_my_claims", "claims:read",
            "add_claim_note", "claims:write",
            "claims_report", "claims:report");

    public static ConfigurableApplicationContext start(int port, String issuer) {
        return new SpringApplicationBuilder(ClaimsMcpServer.class).properties(
                "server.port=" + port,
                "spring.main.banner-mode=off",
                "logging.level.root=WARN",
                "spring.application.name=claims-mcp-server",
                "claimdesk.issuer=" + issuer,
                "claimdesk.resource=http://localhost:" + port).run();
    }

    @Bean
    SecurityFilterChain mcpSecurity(HttpSecurity http, @Value("${claimdesk.issuer}") String issuer,
            @Value("${claimdesk.resource}") String resource) throws Exception {
        ResourceServerSecurity.apply(http, ResourceServerSecurity.jwtDecoder(issuer, resource), issuer, resource,
                "ClaimDesk claims MCP server", List.of("claims:read", "claims:write", "claims:report"));
        http.authorizeHttpRequests(a -> {
            TOOL_SCOPES.forEach((tool, scope) -> a.requestMatchers(toolCall(tool)).hasAuthority("SCOPE_" + scope));
            // initialize, tools/list, ...: any token that can use at least one tool
            a.requestMatchers("/mcp").hasAnyAuthority("SCOPE_claims:read", "SCOPE_claims:report");
            a.anyRequest().denyAll();
        }).exceptionHandling(e -> e.accessDeniedHandler(stepUpChallenge(resource)));
        return http.build();
    }

    @Bean
    ClaimTools claimTools() {
        return new ClaimTools();
    }

    @Bean
    McpServer mcpServer(ClaimTools claimTools) {
        InMemorySyncToolRepository tools = InMemorySyncToolRepository.builder()
                .tools(McpModernToolUtils.toSyncTools(List.of(ToolCallbacks.from(claimTools))))
                .build();
        return McpServer.builder()
                .serverInfo(Implementation.builder("claimdesk-claims", "1.0").build())
                .feature(ToolsFeature.ofSync(tools))
                .requestStateCodec(HmacRequestStateCodec.builder()
                        .key("claimdesk-demo-request-state-key".getBytes(StandardCharsets.UTF_8)).build())
                .build();
    }

    /**
     * The MCP transport. Its context extractor runs on the request thread, after Spring Security,
     * and copies the verified caller into the MCP transport context, where the tools read it.
     */
    @Bean
    WebMvcModernServerTransport mcpTransport(McpServer mcpServer) {
        return WebMvcModernServerTransport.builder(mcpServer)
                .messageEndpoint("/mcp")
                .contextExtractor(request -> request.principal()
                        .filter(JwtAuthenticationToken.class::isInstance)
                        .map(p -> McpTransportContext.create(
                                Map.of(ClaimTools.CALLER, Caller.from((Jwt) ((JwtAuthenticationToken) p).getPrincipal()))))
                        .orElse(McpTransportContext.EMPTY))
                .build();
    }

    @Bean
    RouterFunction<ServerResponse> mcpRoutes(WebMvcModernServerTransport mcpTransport) {
        return mcpTransport.getRouterFunction();
    }

    private static RequestMatcher toolCall(String tool) {
        return request -> "tools/call".equals(request.getHeader("Mcp-Method")) && tool.equals(request.getHeader("Mcp-Name"));
    }

    /**
     * 403 that says WHICH scope is missing, so an MCP client can ask the user for more (step-up
     * authorization) instead of just failing. The scope comes from our map, not from the header.
     */
    private static AccessDeniedHandler stepUpChallenge(String resource) {
        return (request, response, denied) -> {
            String needed = TOOL_SCOPES.getOrDefault(request.getHeader("Mcp-Name"), "claims:read");
            response.setStatus(403);
            response.setHeader("WWW-Authenticate", "Bearer error=\"insufficient_scope\", scope=\"" + needed
                    + "\", resource_metadata=\"" + resource + "/.well-known/oauth-protected-resource\"");
        };
    }
}
