package com.learn.claimdesk.p13_operations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.observation.ChatModelObservationContext;
import org.springframework.ai.chat.observation.ChatModelObservationDocumentation;
import org.springframework.ai.chat.observation.DefaultChatModelObservationConvention;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.FaultInjector.Fault;
import com.learn.claimdesk.core.FaultInjector.FaultException;

import io.micrometer.observation.ObservationRegistry;

/**
 * Wraps the "provider" ChatModel with the defences a model API needs:
 * <pre>
 *   attempt 1 --429--> wait ~base x 1 (+jitter) --> attempt 2 --529--> wait ~base x 2 --> attempt 3 --> OK
 *   attempt n -- no answer within the timeout --> abandoned, counts as a transient failure
 *   primary exhausted --> the FALLBACK model, with its own attempts
 *   a non-transient error (bad request) --> no retry, no fallback: retrying cannot fix it
 * </pre>
 * Every attempt is one {@code gen_ai.client.operation} observation, the one a real provider ChatModel emits, so
 * failed attempts show up in traces and error metrics. The faults come from P3's FaultInjector, target
 * {@code model-api/<model>}. An injected TIMEOUT makes the call HANG, so the timeout below really fires.
 */
public class ResilientChatModel implements ChatModel {

    public record Policy(int maxAttempts, Duration baseDelay, Duration maxDelay, Duration timeout, String fallbackModel) {
        public static Policy defaults() {
            return new Policy(3, Duration.ofMillis(20), Duration.ofMillis(200), Duration.ofMillis(500), "mock-sonnet");
        }
    }

    public record Attempt(String model, int number, String outcome, long backoffMs) {}

    /** 429, 529 and timeouts: the request was fine, the service was not. Worth another try. */
    public static class TransientModelException extends RuntimeException {
        public TransientModelException(String message) {
            super(message);
        }
    }

    private final ChatModel delegate;
    private final FaultInjector faults;
    private final ObservationRegistry registry;
    private final Policy policy;
    private final Random jitter = new Random(42); // seeded: the same delays every run
    private final List<Attempt> attempts = Collections.synchronizedList(new ArrayList<>());
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ResilientChatModel(ChatModel delegate, FaultInjector faults, ObservationRegistry registry, Policy policy) {
        this.delegate = delegate;
        this.faults = faults;
        this.registry = registry;
        this.policy = policy;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        String primary = prompt.getOptions() != null && prompt.getOptions().getModel() != null
                ? prompt.getOptions().getModel() : delegate.getOptions().getModel();
        try {
            return withRetries(withModel(prompt, primary), primary);
        }
        catch (TransientModelException exhausted) {
            String fallback = policy.fallbackModel();
            if (fallback == null || fallback.equals(primary)) throw exhausted;
            System.out.println("  [resilience] " + primary + " still failing after " + policy.maxAttempts()
                    + " attempts -> FALLBACK to " + fallback);
            return withRetries(withModel(prompt, fallback), fallback);
        }
    }

    private ChatResponse withRetries(Prompt prompt, String model) {
        for (int n = 1; ; n++) {
            try {
                ChatResponse response = attempt(prompt, model);
                attempts.add(new Attempt(model, n, "OK", 0));
                return response;
            }
            catch (TransientModelException e) {
                if (n == policy.maxAttempts()) {
                    attempts.add(new Attempt(model, n, e.getMessage() + " -> GIVE UP", 0));
                    throw e;
                }
                long backoff = backoffMillis(n);
                attempts.add(new Attempt(model, n, e.getMessage(), backoff));
                System.out.println("  [resilience] " + model + " attempt " + n + ": " + e.getMessage() + " -> retry in " + backoff + " ms");
                LockSupport.parkNanos(backoff * 1_000_000L); // a real client also honours a retry-after header
            }
            catch (RuntimeException notTransient) {
                attempts.add(new Attempt(model, n, "NOT RETRYABLE: " + notTransient.getClass().getSimpleName(), 0));
                throw notTransient;
            }
        }
    }

    /** Exponential, capped, with "equal jitter": half fixed, half random, so many clients don't retry in step. */
    long backoffMillis(int attempt) {
        long cap = Math.min(policy.maxDelay().toMillis(), policy.baseDelay().toMillis() << (attempt - 1));
        return cap / 2 + (long) (jitter.nextDouble() * (cap / 2.0));
    }

    private ChatResponse attempt(Prompt prompt, String model) {
        ChatModelObservationContext context = ChatModelObservationContext.builder().prompt(prompt).provider("mock").build();
        return ChatModelObservationDocumentation.CHAT_MODEL_OPERATION
                .observation(null, new DefaultChatModelObservationConvention(), () -> context, registry)
                .observe(() -> {
                    Future<ChatResponse> call = executor.submit(() -> {
                        try {
                            faults.check("model-api/" + model);
                        }
                        catch (FaultException e) {
                            if (e.fault() != Fault.TIMEOUT) throw e;
                            Thread.sleep(policy.timeout().toMillis() * 20); // the server hangs; we stop waiting first
                        }
                        return delegate.call(prompt);
                    });
                    try {
                        ChatResponse response = call.get(policy.timeout().toMillis(), TimeUnit.MILLISECONDS);
                        context.setResponse(response);
                        return response;
                    }
                    catch (TimeoutException e) {
                        call.cancel(true); // abandon it; a model call has no side effects, so retrying is safe
                        throw new TransientModelException("no answer within " + policy.timeout().toMillis() + " ms");
                    }
                    catch (ExecutionException e) {
                        if (e.getCause() instanceof FaultException f) throw new TransientModelException(f.getMessage());
                        throw e.getCause() instanceof RuntimeException r ? r : new IllegalStateException(e.getCause());
                    }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("interrupted", e);
                    }
                });
    }

    private static Prompt withModel(Prompt prompt, String model) {
        ChatOptions options = prompt.getOptions() == null ? ChatOptions.builder().model(model).build()
                : prompt.getOptions().mutate().model(model).build();
        return new Prompt(prompt.getInstructions(), options);
    }

    @Override
    public ChatOptions getOptions() {
        return delegate.getOptions();
    }

    public List<Attempt> attempts() {
        return List.copyOf(attempts);
    }
}
