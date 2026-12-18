package com.learn.secureagents.payoutagent;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.events.MainEventBusProcessor;
import org.a2aproject.sdk.server.events.QueueManager;
import org.a2aproject.sdk.server.requesthandlers.DefaultRequestHandler;
import org.a2aproject.sdk.server.requesthandlers.RequestHandler;
import org.a2aproject.sdk.server.tasks.PushNotificationConfigStore;
import org.a2aproject.sdk.server.tasks.TaskStore;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentSkill;
import org.a2aproject.sdk.spec.AuthorizationCodeOAuthFlow;
import org.a2aproject.sdk.spec.OAuth2SecurityScheme;
import org.a2aproject.sdk.spec.OAuthFlows;
import org.a2aproject.sdk.spec.SecurityRequirement;
import org.a2aproject.sdk.spec.TransportProtocol;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.authorization.autoconfigure.servlet.OAuth2AuthorizationServerJwtAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.learn.secureagents.shared.ResourceServerSecurity;

/**
 * The payout agent: an A2A server (spring-ai-a2a + the a2a-java SDK) that is also an OAuth
 * resource server.
 * <pre>
 *  GET  /.well-known/agent-card.json   anyone: the card declares "oauth2, scope payouts:approve"
 *  POST /  (JSON-RPC: message/send,    token for THIS agent (aud) + scope payouts:approve,
 *           tasks/get, ...)            then PayoutExecutor -&gt; PayoutDesk: actor, role, limit,
 *                                      idempotency; TaskOwners: only the creator reads a task
 *  anything else (e.g. /tasks/{id})    denied
 * </pre>
 * The library serves the card and the JSON-RPC endpoint. We supply three beans:
 * the {@link AgentCard}, the {@link AgentExecutor} and a {@link TaskOwners}. Spring Security
 * stays in front of all of it, exactly as before.
 */
@SpringBootApplication(exclude = { OAuth2AuthorizationServerAutoConfiguration.class,
        OAuth2AuthorizationServerJwtAutoConfiguration.class, UserDetailsServiceAutoConfiguration.class })
public class PayoutAgent {

    public static final String CARD_PATH = "/.well-known/agent-card.json";
    public static final String SCHEME = "claimdesk_oauth";

    public static ConfigurableApplicationContext start(int port, String issuer) {
        return new SpringApplicationBuilder(PayoutAgent.class).properties(
                "server.port=" + port,
                "spring.main.banner-mode=off",
                "logging.level.root=WARN",
                "spring.application.name=payout-agent",
                "claimdesk.issuer=" + issuer,
                "claimdesk.resource=http://localhost:" + port).run();
    }

    @Bean
    SecurityFilterChain a2aSecurity(HttpSecurity http, @Value("${claimdesk.issuer}") String issuer,
            @Value("${claimdesk.resource}") String resource) throws Exception {
        ResourceServerSecurity.apply(http, ResourceServerSecurity.jwtDecoder(issuer, resource), issuer, resource,
                "ClaimDesk payout agent", List.of("payouts:approve"));
        http.authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.GET, CARD_PATH).permitAll()
                .requestMatchers(HttpMethod.POST, "/").hasAuthority("SCOPE_payouts:approve")
                .anyRequest().denyAll()); // includes the library's /card and /tasks/** endpoints
        return http.build();
    }

    @Bean
    PayoutDesk payoutDesk() {
        return new PayoutDesk();
    }

    @Bean
    AgentExecutor payoutExecutor(PayoutDesk desk) {
        return new PayoutExecutor(desk);
    }

    @Bean
    TaskOwners taskOwners() {
        return new TaskOwners();
    }

    /**
     * The SDK's request handler with our executor and our task-ownership check. The starter
     * would build the same thing, but see {@link A2aLibraryFixes} for why we build it here.
     */
    @Bean
    RequestHandler requestHandler(AgentExecutor payoutExecutor, TaskOwners taskOwners, TaskStore taskStore,
            QueueManager queueManager, PushNotificationConfigStore pushConfigStore,
            MainEventBusProcessor mainEventBusProcessor, @Qualifier("a2aInternal") Executor a2aInternalExecutor) {
        return A2aLibraryFixes.hideFromSpring(DefaultRequestHandler.builder()
                .agentExecutor(payoutExecutor)
                .taskStore(taskStore)
                .queueManager(queueManager)
                .pushConfigStore(pushConfigStore)
                .mainEventBusProcessor(mainEventBusProcessor)
                .executor(a2aInternalExecutor)
                .eventConsumerExecutor(a2aInternalExecutor)
                .authorizationProvider(taskOwners)
                .authorizationRequired(true)
                .build());
    }

    /** Serve the agent card in A2A's JSON format (see {@link A2aLibraryFixes}). */
    @Bean
    WebMvcConfigurer agentCardJson() {
        return new WebMvcConfigurer() {
            @Override
            public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
                builder.addCustomConverter(A2aLibraryFixes.agentCardJson());
            }
        };
    }

    /**
     * Replaces the library's agent thread pool (same bean name) with one that carries the
     * request's SecurityContext onto the agent thread. Without this, the executor would run
     * with no idea who called.
     */
    @Bean
    @Qualifier("a2aInternal")
    Executor a2aInternalExecutor() {
        // One virtual thread per task: the SDK parks event consumers on this executor while
        // they wait, so a small fixed pool can starve ("Timeout waiting for task consumption").
        SimpleAsyncTaskExecutor threads = new SimpleAsyncTaskExecutor("a2a-agent-");
        threads.setVirtualThreads(true);
        threads.setTaskDecorator(DelegatingSecurityContextRunnable::new); // captured on the request thread
        return threads;
    }

    @Bean
    AgentCard agentCard(@Value("${claimdesk.issuer}") String issuer, @Value("${claimdesk.resource}") String resource) {
        OAuth2SecurityScheme oauth = OAuth2SecurityScheme.builder()
                .description("Bearer token whose audience is this agent. Get it by OAuth 2.0 token exchange "
                        + "(RFC 8693) from the signed-in user's token.")
                .oauth2MetadataUrl(issuer + "/.well-known/oauth-authorization-server")
                .flows(OAuthFlows.builder().authorizationCode(new AuthorizationCodeOAuthFlow(
                        issuer + "/oauth2/authorize", null,
                        Map.of("payouts:approve", "Approve claim payouts within your limit"),
                        issuer + "/oauth2/token", true)).build())
                .build();
        return AgentCard.builder()
                .name("ClaimDesk payout agent")
                .description("Approves motor and home claim payouts.")
                .version("1.0")
                .supportedInterfaces(List.of(new AgentInterface(TransportProtocol.JSONRPC.asString(), resource)))
                .capabilities(AgentCapabilities.builder().streaming(false).pushNotifications(false).build())
                .defaultInputModes(List.of("text/plain", "application/json"))
                .defaultOutputModes(List.of("text/plain"))
                .skills(List.of(AgentSkill.builder().id("approve_payout").name("Approve payout")
                        .description("Approve a payout on a claim, within the signed-in adjuster's limit.")
                        .tags(List.of("payout")).build()))
                .securitySchemes(Map.of(SCHEME, oauth))
                .securityRequirements(List.of(SecurityRequirement.builder()
                        .scheme(SCHEME, List.of("payouts:approve")).build()))
                .build();
    }
}
