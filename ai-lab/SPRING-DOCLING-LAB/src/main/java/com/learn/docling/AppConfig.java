package com.learn.docling;

import java.time.Duration;

import ai.docling.serve.api.DoclingServeApi;
import com.learn.docling.mock.ExtractiveChatModel;
import com.learn.docling.mock.HashingEmbeddingModel;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * All the wiring in one place.
 *
 * <p>The two model beans are the seams. By default they are the no-API-key mocks. Set
 * {@code claimdesk.chat-model=provider} (and/or {@code claimdesk.embedding-model=provider}) and add a
 * Spring AI model starter, and the mock bean disappears: the starter's auto-configured
 * {@link ChatModel}/{@link EmbeddingModel} is injected instead. Nothing else changes.
 */
@Configuration
class AppConfig {

    /**
     * The official client finds Jackson 3 on the classpath and picks its Jackson 3 implementation. For an
     * http:// URL it forces HTTP/1.1 itself (Docling's uvicorn server breaks the JDK client's HTTP/2 upgrade).
     */
    @Bean
    DoclingServeApi doclingServeApi(@Value("${docling.base-url}") String baseUrl,
                                    @Value("${docling.read-timeout}") Duration readTimeout) {
        return DoclingServeApi.builder()
                .baseUrl(baseUrl)
                .readTimeout(readTimeout) // the client's default is 30s: a big PDF on CPU needs longer
                .build();
    }

    @Bean
    DoclingClient doclingClient(DoclingServeApi doclingServeApi) {
        return new DoclingClient(doclingServeApi);
    }

    @Bean
    @ConditionalOnProperty(name = "claimdesk.chat-model", havingValue = "mock", matchIfMissing = true)
    ChatModel extractiveChatModel() {
        return new ExtractiveChatModel();
    }

    @Bean
    @ConditionalOnProperty(name = "claimdesk.embedding-model", havingValue = "mock", matchIfMissing = true)
    EmbeddingModel hashingEmbeddingModel() {
        return new HashingEmbeddingModel();
    }

    /** In memory, in this JVM: gone when the app stops. Production: PgVector, Redis, Elasticsearch ... */
    @Bean
    VectorStore vectorStore(EmbeddingModel embeddingModel) {
        return SimpleVectorStore.builder(embeddingModel).build();
    }

    @Bean
    ChatClient chatClient(ChatModel chatModel) {
        return ChatClient.builder(chatModel)
                .defaultSystem("""
                        You are ClaimDesk's document assistant for Kestrel Mutual claims handlers.
                        Answer only from the context you are given. Quote amounts, dates and claim numbers exactly.
                        Name the section you used. If the context does not contain the answer, say so.""")
                .build();
    }

    @Bean
    MarkdownChunker markdownChunker() {
        return new MarkdownChunker();
    }

    @Bean
    DocumentQaService documentQaService(DoclingClient docling, MarkdownChunker chunker, VectorStore vectorStore,
                                        ChatClient chatClient) {
        return new DocumentQaService(docling, chunker, vectorStore, chatClient);
    }
}
