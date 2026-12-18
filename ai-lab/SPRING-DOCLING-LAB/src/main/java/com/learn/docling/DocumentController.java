package com.learn.docling;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * <pre>
 *   curl -F "file=@samples/claim-form-CLM-1001.pdf" http://localhost:8080/documents
 *   curl -H "Content-Type: application/json" -d '{"question":"What was the date of loss?"}' http://localhost:8080/ask
 *   curl http://localhost:8080/docling/health
 * </pre>
 */
@RestController
class DocumentController {

    private final DocumentQaService service;
    private final DoclingClient docling;

    DocumentController(DocumentQaService service, DoclingClient docling) {
        this.service = service;
        this.docling = docling;
    }

    /** Upload a PDF or DOCX: Docling converts it, the chunks go into the vector store. */
    @PostMapping("/documents")
    DocumentQaService.IngestResult ingest(@RequestParam("file") MultipartFile file) {
        return service.ingest(file.getResource()); // getResource() keeps the original file name
    }

    @PostMapping("/ask")
    DocumentQaService.Answer ask(@RequestBody Question question) {
        return service.ask(question.question());
    }

    @GetMapping("/docling/health")
    Map<String, Boolean> doclingHealth() {
        return Map.of("doclingUp", docling.isHealthy());
    }

    record Question(String question) {
    }
}
