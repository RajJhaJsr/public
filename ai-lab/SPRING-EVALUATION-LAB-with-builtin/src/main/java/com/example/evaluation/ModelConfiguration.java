package com.example.evaluation;

import org.springframework.ai.chat.model.ChatModel;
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

@Configuration
public class ModelConfiguration {
    @Bean("generatorModel")
    ChatModel generatorModel(LabProperties p, GoldenDataset data) {
        return p.demo() ? new DemoFixtureModel(data, true) : ollama(p.generator(), p.readTimeoutSeconds());
    }

    @Bean("judgeModel")
    ChatModel judgeModel(LabProperties p, GoldenDataset data) {
        // A separate instance, model name, endpoint and prompt. No generator conversation memory.
        return p.demo() ? new DemoFixtureModel(data, false) : ollama(p.judge(), p.readTimeoutSeconds());
    }

    public static ChatModel ollama(LabProperties.ModelSettings settings, int timeoutSeconds) {
        var transport = new SimpleClientHttpRequestFactory();
        transport.setConnectTimeout(3000);
        transport.setReadTimeout(timeoutSeconds * 1000);
        var api = OllamaApi.builder().baseUrl(settings.baseUrl())
                .restClientBuilder(RestClient.builder().requestFactory(transport)).build();
        return OllamaChatModel.builder().ollamaApi(api)
                .options(OllamaChatOptions.builder().model(settings.model())
                        .temperature(0.0).numPredict(1200).numCtx(8192).build())
                // Never download large models or retry for minutes as a side effect of a request.
                .modelManagementOptions(ModelManagementOptions.builder()
                        .pullModelStrategy(PullModelStrategy.NEVER).build())
                .retryTemplate(new RetryTemplate(RetryPolicy.withMaxRetries(0)))
                .build();
    }
}
