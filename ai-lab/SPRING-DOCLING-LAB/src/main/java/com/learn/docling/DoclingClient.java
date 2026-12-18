package com.learn.docling;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Base64;

import ai.docling.serve.api.DoclingServeApi;
import ai.docling.serve.api.convert.request.ConvertDocumentRequest;
import ai.docling.serve.api.convert.request.options.ConvertDocumentOptions;
import ai.docling.serve.api.convert.request.options.OutputFormat;
import ai.docling.serve.api.convert.request.source.FileSource;
import ai.docling.serve.api.convert.response.ConvertDocumentResponse;
import ai.docling.serve.api.convert.response.InBodyConvertDocumentResponse;

import org.springframework.core.io.Resource;

/**
 * This app's view of Docling: "give me the Markdown for this file". It uses the official Docling Java
 * client ({@code ai.docling:docling-serve-client}) for the HTTP call to Docling Serve, the Docker
 * container from docker-compose.yml.
 *
 * <pre>
 *   DoclingServeApi.convertSource(request)
 *     POST /v1/convert/source            application/json
 *     {"options": {"to_formats": ["md"]},
 *      "sources": [{"kind": "file", "filename": "claim-form.pdf", "base64_string": "JVBERi0x..."}]}
 *   200  {"document": {"filename": "...", "md_content": "## ..."}, "status": "success",
 *         "errors": [], "processing_time": 3.2}
 * </pre>
 *
 * The client sends the file base64-encoded inside JSON (about a third bigger than the file), not as a
 * multipart upload to /v1/convert/file. The call is synchronous: Docling converts while we wait, up to
 * DOCLING_SERVE_MAX_SYNC_WAIT seconds on the server and the client's read timeout here. Big batches would
 * use {@code convertSourceAsync}, which submits a task and polls it.
 */
public class DoclingClient {

    private final DoclingServeApi docling;

    /** @param docling built with {@code DoclingServeApi.builder().baseUrl(..).readTimeout(..).build()} */
    public DoclingClient(DoclingServeApi docling) {
        this.docling = docling;
    }

    /** Sends one file to Docling and returns its Markdown. The resource must have a file name. */
    public Conversion toMarkdown(Resource file) {
        String fileName = file.getFilename();
        if (fileName == null) {
            throw new DoclingException("A file name is needed: Docling detects the format from the extension");
        }
        ConvertDocumentRequest request = ConvertDocumentRequest.builder()
                .source(FileSource.builder().filename(fileName).base64String(base64(file)).build())
                .options(ConvertDocumentOptions.builder().toFormat(OutputFormat.MARKDOWN).build())
                .build();

        ConvertDocumentResponse response = docling.convertSource(request); // HTTP errors -> DoclingServeClientException

        // The response type is sealed: IN_BODY (what we asked for), ZIP or pre-signed URL (other targets).
        if (!(response instanceof InBodyConvertDocumentResponse inBody) || inBody.getDocument() == null
                || inBody.getDocument().getMarkdownContent() == null) {
            throw new DoclingException("Docling returned no Markdown for " + fileName);
        }
        if (!"success".equals(inBody.getStatus())) {
            // "partial_success" still has Markdown, but some pages failed: do not index half a document silently.
            throw new DoclingException("Docling status '" + inBody.getStatus() + "' for " + fileName
                    + ": " + inBody.getErrors());
        }
        double seconds = inBody.getProcessingTime() == null ? 0 : inBody.getProcessingTime();
        return new Conversion(fileName, inBody.getDocument().getMarkdownContent(), seconds);
    }

    /** GET /health returns {"status":"ok"} once the server is up. */
    public boolean isHealthy() {
        try {
            return "ok".equals(docling.health().getStatus());
        }
        catch (RuntimeException e) {
            return false;
        }
    }

    private static String base64(Resource file) {
        try {
            return Base64.getEncoder().encodeToString(file.getContentAsByteArray());
        }
        catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + file.getFilename(), e);
        }
    }

    /** What the rest of the app needs from a conversion. */
    public record Conversion(String fileName, String markdown, double processingSeconds) {
    }

    public static class DoclingException extends RuntimeException {
        public DoclingException(String message) {
            super(message);
        }
    }
}
