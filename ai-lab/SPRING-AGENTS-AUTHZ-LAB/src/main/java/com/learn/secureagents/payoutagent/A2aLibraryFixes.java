package com.learn.secureagents.payoutagent;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;

import org.a2aproject.sdk.jsonrpc.common.json.JsonProcessingException;
import org.a2aproject.sdk.jsonrpc.common.json.JsonUtil;
import org.a2aproject.sdk.server.requesthandlers.DefaultRequestHandler;
import org.a2aproject.sdk.server.requesthandlers.RequestHandler;
import org.a2aproject.sdk.spec.AgentCard;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpOutputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractHttpMessageConverter;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.converter.HttpMessageNotWritableException;

/**
 * Two gaps found while running spring-ai-a2a 0.4.0 (a2a-java 1.4.0.Final) on Spring Boot 4.2.
 * Both were found by this project's tests; remove each fix once the library handles it.
 * <ol>
 * <li><b>The agent card is written by Spring's Jackson, not by the A2A SDK.</b> Jackson
 * writes the SDK's records field by field, so a security scheme loses its A2A type wrapper
 * ({@code "oauth2SecurityScheme": {...}}) and the SDK's own client cannot read the card
 * ("Could not unmarshal agent card response"). {@link #agentCardJson()} writes
 * {@link AgentCard} with the SDK's {@link JsonUtil} instead.</li>
 * <li><b>Task authorization is silently switched off, and then everything is denied.</b>
 * {@link DefaultRequestHandler} carries a CDI-style {@code @PostConstruct initConfig()}.
 * Spring calls it on the starter's bean after the builder has run, and it resets the
 * {@code TaskAuthorizationProvider} to null (it looks for a CDI {@code Instance} that does
 * not exist under Spring). With {@code a2a.authorization.required=true}, the default, every
 * call then answers "Task not found". {@link #hideFromSpring(RequestHandler)} hands Spring a
 * plain interface proxy, so the builder's settings survive.</li>
 * <li><b>A blocking {@code message/send} can stall when the agent answers instantly.</b>
 * When an executor emitted "submitted" and then a final state straight away, the SDK
 * sometimes waited out its consumption timeout and answered with an internal error
 * ("Timeout waiting for task ... consumption"). It was timing-dependent: it vanished with
 * debug logging on. {@link PayoutExecutor} therefore emits a single, final event per
 * request, which made the suite reliably green. No code here; just the rule.</li>
 * </ol>
 */
public final class A2aLibraryFixes {

    private A2aLibraryFixes() {
    }

    /** Writes the agent card in A2A's own JSON format. Custom converters run before Jackson. */
    static AbstractHttpMessageConverter<AgentCard> agentCardJson() {
        return new AbstractHttpMessageConverter<>(MediaType.APPLICATION_JSON) {
            @Override
            protected boolean supports(Class<?> clazz) {
                return AgentCard.class.isAssignableFrom(clazz);
            }

            @Override
            public boolean canRead(Class<?> clazz, MediaType mediaType) {
                return false; // write-only: the card is only ever served
            }

            @Override
            protected AgentCard readInternal(Class<? extends AgentCard> clazz, HttpInputMessage input) {
                throw new HttpMessageNotReadableException("agent cards are not accepted", input);
            }

            @Override
            protected void writeInternal(AgentCard card, HttpOutputMessage output) throws IOException {
                try {
                    output.getBody().write(JsonUtil.toJson(card).getBytes(StandardCharsets.UTF_8));
                }
                catch (JsonProcessingException e) {
                    throw new HttpMessageNotWritableException("could not write agent card", e);
                }
            }
        };
    }

    /** The same handler behind a JDK proxy: Spring sees no {@code @PostConstruct} to call. */
    static RequestHandler hideFromSpring(RequestHandler handler) {
        return (RequestHandler) Proxy.newProxyInstance(RequestHandler.class.getClassLoader(),
                new Class<?>[] { RequestHandler.class }, (proxy, method, args) -> {
                    try {
                        return method.invoke(handler, args);
                    }
                    catch (InvocationTargetException e) {
                        throw e.getCause(); // e.g. the A2A errors the JSON-RPC layer turns into replies
                    }
                });
    }
}
