package com.example.paymentai.config;

import com.example.paymentai.adapters.*;
import com.example.paymentai.domain.*;
import com.example.paymentai.domain.Ports.*;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.evaluation.RelevancyEvaluator;
import org.springframework.ai.evaluation.FactCheckingEvaluator;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class ModelConfiguration {
    @Bean EvidenceProvider evidenceProvider() { return new SyntheticPaymentBackend(); }
    @Bean PaymentAnswerValidator paymentAnswerValidator() { return new PaymentAnswerValidator(); }
    @Bean QualityGate qualityGate() { return new QualityGate(); }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name="app.mode", havingValue="demo", matchIfMissing=true)
    static class DemoConfig {
        @Bean Generator generator() { return new DemoModels.GeneratorImpl(); }
        @Bean Judge judge() { return new DemoModels.JudgeImpl(); }
        @Bean Optimizer optimizer() { return new DemoModels.OptimizerImpl(); }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name="app.mode", havingValue="local")
    static class LocalConfig {
        @Bean("generatorModel") ChatModel generatorModel(
                @Value("${app.models.generator.base-url}") String base,
                @Value("${app.models.generator.model}") String model,
                @Value("${app.models.api-key}") String apiKey) {
            return OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl(base).apiKey(apiKey).model(model).temperature(0.2).build()).build();
        }
        @Bean("judgeModel") ChatModel judgeModel(
                @Value("${app.models.judge.base-url}") String base,
                @Value("${app.models.judge.model}") String model,
                @Value("${app.models.api-key}") String apiKey) {
            return OpenAiChatModel.builder().options(OpenAiChatOptions.builder()
                .baseUrl(base).apiKey(apiKey).model(model).temperature(0.0).build()).build();
        }
        @Bean("generatorClient") ChatClient generatorClient(@Qualifier("generatorModel") ChatModel model) {
            return ChatClient.builder(model).build();
        }
        @Bean("judgeClient") ChatClient judgeClient(@Qualifier("judgeModel") ChatModel model) {
            return ChatClient.builder(model).build();
        }
        @Bean Generator generator(@Qualifier("generatorClient") ChatClient client, JsonMapper json) {
            return new SpringAiModels.GeneratorImpl(client, json);
        }
        @Bean Judge judge(@Qualifier("judgeClient") ChatClient client, JsonMapper json) {
            return new SpringAiModels.JudgeImpl(client, json);
        }
        @Bean Optimizer optimizer(@Qualifier("generatorClient") ChatClient client, JsonMapper json) {
            return new SpringAiModels.OptimizerImpl(client, json);
        }
    }
}
