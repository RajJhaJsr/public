package com.learn.docling;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Component;

/**
 * The end-to-end demo: ingest every PDF/DOCX in samples/, then ask questions and print answers + sources.
 *
 * <pre>
 *   mvn spring-boot:run -Dspring-boot.run.profiles=demo
 * </pre>
 *
 * The "demo" profile (application-demo.yml) sets claimdesk.demo=true and switches the web server off,
 * so the app runs this once and exits.
 */
@Component
@ConditionalOnProperty(name = "claimdesk.demo", havingValue = "true")
class DemoRunner implements CommandLineRunner {

    static final List<String> QUESTIONS = List.of(
            "What is the total of the items claimed?",
            "What was the date of loss?",
            "What is the excess for escape of water?",
            "How many days do I have to report a claim?",
            "Who won the football match yesterday?");

    private final DocumentQaService service;
    private final DoclingClient docling;
    private final String samplesDir;

    DemoRunner(DocumentQaService service, DoclingClient docling, @Value("${claimdesk.samples-dir}") String samplesDir) {
        this.service = service;
        this.docling = docling;
        this.samplesDir = samplesDir;
    }

    @Override
    public void run(String... args) {
        if (!docling.isHealthy()) {
            System.out.println("Docling is not reachable. Start it with: docker compose up -d");
            return;
        }
        File[] files = new File(samplesDir).listFiles((dir, name) -> name.endsWith(".pdf") || name.endsWith(".docx"));
        if (files == null || files.length == 0) {
            System.out.println("No .pdf or .docx files in " + new File(samplesDir).getAbsolutePath());
            return;
        }
        Arrays.sort(files);
        for (File file : files) {
            DocumentQaService.IngestResult result = service.ingest(new FileSystemResource(file));
            System.out.printf("%n=== INGEST %s  (Docling %.1fs, %d chunks)%n", result.fileName(),
                    result.doclingSeconds(), result.chunkIds().size());
            System.out.println("--- Markdown from Docling ---");
            System.out.println(result.markdown().strip());
            System.out.println("--- chunk ids: " + result.chunkIds());
        }
        for (String question : QUESTIONS) {
            DocumentQaService.Answer answer = service.ask(question);
            System.out.printf("%n=== Q: %s%n    A: %s%n", answer.question(), answer.answer());
            for (DocumentQaService.Source source : answer.sources()) {
                System.out.printf("       source %-40s score %.2f  section \"%s\"%n", source.chunkId(),
                        source.score(), source.section());
            }
        }
    }
}
