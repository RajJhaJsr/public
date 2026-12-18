package com.learn.docling;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Docling turns claim documents (PDF, DOCX) into Markdown; Spring AI chunks, embeds, retrieves and answers.
 *
 * <pre>
 *   docker compose up -d                                   start Docling Serve on :5001
 *   mvn spring-boot:run -Dspring-boot.run.arguments=--claimdesk.demo=true    ingest samples/, ask, exit
 *   mvn spring-boot:run                                    REST: POST /documents, POST /ask
 * </pre>
 */
@SpringBootApplication
public class ClaimDeskDoclingApplication {

    public static void main(String[] args) {
        SpringApplication.run(ClaimDeskDoclingApplication.class, args);
    }
}
