package com.example.evaluation;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.ollama.management.ModelManagementOptions;
import org.springframework.ai.ollama.management.PullModelStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import com.example.evaluation.ops.LabTelemetry;
import io.opentelemetry.api.trace.Span;

@Configuration
public class ModelConfiguration {
    @Bean("generatorModel")
    ChatModel generatorModel(LabProperties p, GoldenDataset data) {
        return p.demo() ? new DemoFixtureModel(data, true) : ollama(p.generator(), p.readTimeoutSeconds(), 320);
    }

    @Bean("judgeModel")
    ChatModel judgeModel(LabProperties p, GoldenDataset data, LabTelemetry telemetry) {
        // A separate instance, model name, endpoint and prompt. No generator conversation memory.
        ChatModel delegate = p.demo() ? new DemoFixtureModel(data, false) : ollama(p.judge(), p.readTimeoutSeconds());
        return new ChatModel() {
            // ChatClient copies default options from this decorator. Without them,
            // Ollama receives a request with no model and fails before making HTTP calls.
            @Override public ChatOptions getOptions() { return delegate.getOptions(); }
            @Override public ChatResponse call(Prompt prompt) {
                return Span.current().getSpanContext().isValid()
                        ? telemetry.modelCall(delegate, prompt, "judge", p.demo() ? "scripted-judge" : p.judge().model(), null)
                        : delegate.call(prompt);
            }
        };
    }

    public static ChatModel ollama(LabProperties.ModelSettings settings, int timeoutSeconds) {
        return ollama(settings, timeoutSeconds, 1200);
    }

    public static ChatModel ollama(LabProperties.ModelSettings settings, int timeoutSeconds, int maxTokens) {
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(3000);
        transport.setReadTimeout(timeoutSeconds * 1000);
        var api = OllamaApi.builder().baseUrl(settings.baseUrl())
                .restClientBuilder(RestClient.builder().requestFactory(transport)).build();
        return OllamaChatModel.builder().ollamaApi(api)
                .options(OllamaChatOptions.builder().model(settings.model())
                        .temperature(0.0).numPredict(maxTokens).numCtx(8192).build())
                // Never download large models or retry for minutes as a side effect of a request.
                .modelManagementOptions(ModelManagementOptions.builder()
                        .pullModelStrategy(PullModelStrategy.NEVER).build())
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0)))
                .build();
    }
}
