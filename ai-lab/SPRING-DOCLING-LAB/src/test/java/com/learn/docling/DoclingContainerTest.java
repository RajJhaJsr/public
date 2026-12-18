package com.learn.docling;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.FileSystemResource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Integration test against the REAL Docling container (docker compose up -d). Skipped, not failed, when
 * nothing answers on http://localhost:5001/health. Mock models, real document conversion.
 *
 * <pre>
 *   mvn test -Dtest=DoclingContainerTest
 * </pre>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DoclingContainerTest {

    @Autowired
    DocumentQaService service;

    @BeforeAll
    static void doclingMustBeRunning() {
        assumeTrue(isUp("http://localhost:5001/health"), "Docling is not running: docker compose up -d");
    }

    @Test
    void realPdf_convertedByDocling_tableSurvives_andQuestionIsAnswered() {
        DocumentQaService.IngestResult ingested = service.ingest(new FileSystemResource("samples/claim-form-CLM-1001.pdf"));

        // Docling's layout model found the section headings and its table model rebuilt the table.
        assertThat(ingested.markdown()).contains("## 3. Items claimed");
        assertThat(ingested.markdown()).containsPattern("\\|\\s*Total\\s*\\|.*4,200\\.00");

        DocumentQaService.Answer answer = service.ask("What is the total of the items claimed?");
        assertThat(answer.answer()).contains("4,200.00");
        assertThat(answer.sources()).extracting(DocumentQaService.Source::file).contains("claim-form-CLM-1001.pdf");
    }

    @Test
    void realDocx_headingsAndTable_becomeMarkdown() {
        DocumentQaService.IngestResult ingested = service.ingest(
                new FileSystemResource("samples/policy-wording-home-2025-v2.docx"));

        assertThat(ingested.markdown()).contains("## Excess", "Escape of water");

        DocumentQaService.Answer answer = service.ask("What is the excess for escape of water?");
        assertThat(answer.answer()).contains("500").contains("[section: Excess]");
    }

    private static boolean isUp(String url) {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(3)).build(), HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200;
        }
        catch (Exception e) {
            return false;
        }
    }
}
