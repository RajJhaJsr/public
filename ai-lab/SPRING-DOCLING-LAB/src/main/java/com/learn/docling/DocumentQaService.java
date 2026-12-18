package com.learn.docling;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;

/**
 * The whole pipeline in two methods.
 *
 * <pre>
 *   ingest(file):  Docling (PDF/DOCX -> Markdown) -> MarkdownChunker -> VectorStore.add (embeds each chunk)
 *   ask(question): ChatClient + QuestionAnswerAdvisor (search top 4 chunks, paste them into the prompt)
 *                  -> ChatModel -> answer + the chunks it was given = sources
 * </pre>
 */
public class DocumentQaService {

    private static final Logger log = LoggerFactory.getLogger(DocumentQaService.class);

    private final DoclingClient docling;
    private final MarkdownChunker chunker;
    private final VectorStore vectorStore;
    private final ChatClient chatClient;
    private final QuestionAnswerAdvisor retrieval;

    public DocumentQaService(DoclingClient docling, MarkdownChunker chunker, VectorStore vectorStore,
                             ChatClient chatClient) {
        this.docling = docling;
        this.chunker = chunker;
        this.vectorStore = vectorStore;
        this.chatClient = chatClient;
        this.retrieval = QuestionAnswerAdvisor.builder(vectorStore)
                .searchRequest(SearchRequest.builder().topK(4).similarityThreshold(0.1).build())
                .build();
    }

    public IngestResult ingest(Resource file) {
        DoclingClient.Conversion conversion = docling.toMarkdown(file);
        List<Document> chunks = chunker.chunk(conversion.fileName(), conversion.markdown());
        vectorStore.add(chunks);
        log.info("Ingested {}: Docling {}s, {} chars of Markdown, {} chunks", conversion.fileName(),
                conversion.processingSeconds(), conversion.markdown().length(), chunks.size());
        return new IngestResult(conversion.fileName(), conversion.processingSeconds(),
                conversion.markdown(), chunks.stream().map(c -> c.getId()).toList());
    }

    public Answer ask(String question) {
        ChatResponse response = chatClient.prompt()
                .user(question)
                .advisors(retrieval)
                .call()
                .chatResponse();

        // The advisor puts the chunks it retrieved into the response metadata: those are the sources.
        List<Document> retrieved = response.getMetadata().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        List<Source> sources = retrieved == null ? List.of() : retrieved.stream()
                .map(d -> new Source(d.getId(), String.valueOf(d.getMetadata().get("source")),
                        String.valueOf(d.getMetadata().get("section")), d.getScore()))
                .toList();
        return new Answer(question, response.getResult().getOutput().getText(), sources);
    }

    public record IngestResult(String fileName, double doclingSeconds, String markdown, List<String> chunkIds) {
    }

    public record Answer(String question, String answer, List<Source> sources) {
    }

    public record Source(String chunkId, String file, String section, Double score) {
    }
}
