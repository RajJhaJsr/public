package com.example.agents;

import org.springframework.context.annotation.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.*;
import org.springframework.ai.ollama.management.*;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.core.retry.*;
import java.util.concurrent.*;

@Configuration
public class LabConfiguration {
    @Bean Reasoner reasoner(LabProperties settings) {
        if (settings.mode().equals("demo")) return new Reasoner.Demo();
        // Explicit construction avoids requiring a model service when learning in demo mode.
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(2000);
        transport.setReadTimeout(15000);
        var api = OllamaApi.builder().baseUrl(settings.ollamaUrl())
                .restClientBuilder(RestClient.builder().requestFactory(transport)).build();
        var model = OllamaChatModel.builder().ollamaApi(api)
                .options(OllamaChatOptions.builder().model(settings.model()).temperature(0.0)
                        .numPredict(400).numCtx(4096).build())
                .modelManagementOptions(ModelManagementOptions.builder().pullModelStrategy(PullModelStrategy.NEVER).build())
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0))).build();
        return new OllamaReasoner(ChatClient.create(model));
    }
    // Separate pools prevent a coordinator waiting on child jobs from starving those jobs.
    @Bean(destroyMethod="shutdownNow") ExecutorService orchestrationPool() { return pool("coordinator", 4, 8); }
    @Bean(destroyMethod="shutdownNow") ExecutorService delegationPool() { return pool("delegation", 8, 16); }
    @Bean(destroyMethod="shutdownNow") ExecutorService specialistPool() { return pool("specialist", 4, 16); }
    static ExecutorService pool(String name, int workers, int queueSize) {
        var counter = new java.util.concurrent.atomic.AtomicInteger();
        return new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueSize), r -> new Thread(r, name + "-" + counter.incrementAndGet()),
                new ThreadPoolExecutor.AbortPolicy());
    }
}
