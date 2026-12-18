package com.learn.docling;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import ai.docling.serve.api.DoclingServeApi;
import com.learn.docling.mock.ExtractiveChatModel;
import com.learn.docling.mock.HashingEmbeddingModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The whole pipeline with NO Docker and NO API key: Docling is a
 * {@link FakeDoclingServer} on a random port that replays a response captured from the real container
 * (src/test/resources/docling/), the HTTP call is made by the official Docling Java client, and the models are the mocks from com.learn.docling.mock.
 *
 * <pre>
 *   mvn test -Dtest=DoclingPipelineTest
 *   mvn test -Dtest=DoclingPipelineTest#stage4*
 * </pre>
 */
class DoclingPipelineTest {

    private FakeDoclingServer doclingServer;
    private DoclingClient docling;

    @BeforeEach
    void fakeDocling() throws IOException {
        doclingServer = new FakeDoclingServer();
        doclingServer.convertWillReturn(cannedResponse());
        docling = new DoclingClient(DoclingServeApi.builder().baseUrl(doclingServer.baseUrl()).build());
    }

    @AfterEach
    void stopFakeDocling() {
        doclingServer.close();
    }

    @Test
    void stage1_chunker_oneChunkPerHeadingSection_tablesStayWhole() {
        String markdown = """
                ## Kestrel Mutual

                ## 2. Claim details

                Claim number: CLM-1001

                ## 3. Items claimed

                | Item | Amount (GBP) |
                |------|--------------|
                | Total | 4,200.00 |
                <!-- image -->
                """;

        List<Document> chunks = new MarkdownChunker().chunk("form.pdf", markdown);

        // "Kestrel Mutual" has no body of its own, so it makes no chunk.
        assertThat(chunks).extracting(Document::getId).containsExactly("form.pdf#0", "form.pdf#1");
        assertThat(chunks.get(1).getText()).isEqualTo("""
                ## 3. Items claimed
                | Item | Amount (GBP) |
                |------|--------------|
                | Total | 4,200.00 |""");
        assertThat(chunks.get(1).getMetadata())
                .containsEntry("source", "form.pdf")
                .containsEntry("section", "3. Items claimed");
    }

    @Test
    void stage2_doclingClient_sendsTheFileAsBase64Json_andReadsMdContent() {
        DoclingClient.Conversion conversion = docling.toMarkdown(pdf("claim-form-CLM-1001.pdf"));

        // What went over the wire: JSON to /v1/convert/source, the file inside it as base64.
        assertThat(doclingServer.lastPath()).isEqualTo("/v1/convert/source");
        assertThat(doclingServer.lastContentType()).startsWith("application/json");
        assertThat(doclingServer.lastBody())
                .contains("\"filename\":\"claim-form-CLM-1001.pdf\"")
                .contains("\"base64_string\":\"" + Base64.getEncoder().encodeToString(PDF_BYTES) + "\"")
                .contains("\"to_formats\":[\"md\"]");

        assertThat(conversion.fileName()).isEqualTo("claim-form-CLM-1001.pdf");
        assertThat(conversion.markdown()).contains("## 3. Items claimed", "| Total");
        assertThat(conversion.processingSeconds()).isPositive();
    }

    @Test
    void stage3_doclingClient_partialSuccess_isAnError_notHalfADocument() {
        doclingServer.convertWillReturn("""
                {"document": {"filename": "x.pdf", "md_content": "## Page 1 only"},
                 "status": "partial_success", "errors": [{"error_message": "page 2 failed"}],
                 "processing_time": 1.0}""");

        assertThatThrownBy(() -> docling.toMarkdown(pdf("x.pdf")))
                .isInstanceOf(DoclingClient.DoclingException.class)
                .hasMessageContaining("partial_success");
    }

    @Test
    void stage4_ingestThenAsk_answersFromTheDocument_withSources() {
        DocumentQaService service = service();

        DocumentQaService.IngestResult ingested = service.ingest(pdf("claim-form-CLM-1001.pdf"));
        assertThat(ingested.chunkIds()).hasSize(4); // 4 sections with a body

        DocumentQaService.Answer answer = service.ask("What is the total of the items claimed?");

        assertThat(answer.answer()).contains("4,200.00").contains("[section: 3. Items claimed]");
        assertThat(answer.sources()).isNotEmpty();
        assertThat(answer.sources().get(0).section()).isEqualTo("3. Items claimed"); // best match first
        assertThat(answer.sources()).allSatisfy(s -> assertThat(s.file()).isEqualTo("claim-form-CLM-1001.pdf"));
    }

    @Test
    void stage5_questionTheDocumentsCannotAnswer_saysSo_andHasNoSources() {
        DocumentQaService service = service();
        service.ingest(pdf("claim-form-CLM-1001.pdf"));

        DocumentQaService.Answer answer = service.ask("Who won the football match yesterday?");

        assertThat(answer.answer()).isEqualTo("I can't answer that from the claim documents.");
        assertThat(answer.sources()).isEmpty(); // nothing passed the similarity threshold
    }

    private DocumentQaService service() {
        SimpleVectorStore store = SimpleVectorStore.builder(new HashingEmbeddingModel()).build();
        ChatClient chatClient = ChatClient.builder(new ExtractiveChatModel()).build();
        return new DocumentQaService(docling, new MarkdownChunker(), store, chatClient);
    }

    private static String cannedResponse() throws IOException {
        return new ClassPathResource("docling/convert-claim-form.json").getContentAsString(StandardCharsets.UTF_8);
    }

    private static final byte[] PDF_BYTES = "%PDF-1.7 fake".getBytes(StandardCharsets.US_ASCII);

    /** The bytes don't matter (Docling is faked); the file name does. */
    private static ByteArrayResource pdf(String name) {
        return new ByteArrayResource(PDF_BYTES) {
            @Override
            public String getFilename() {
                return name;
            }
        };
    }
}
