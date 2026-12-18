package com.learn.claimdesk.p06_retrieval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.core.io.ClassPathResource;

/**
 * Turns policy wording files into chunks with metadata and loads them into a {@link SimpleVectorStore}.
 * Kept thin on purpose: HOW the agent uses retrieval is the lesson, not the indexing pipeline.
 *
 * <p>Chunking rule: one chunk per "Section N - Title". Sections are the natural unit here: small
 * enough to be specific, big enough to keep a rule and its exceptions together ("we cover storm...
 * we do not cover fences unless..."). Splitting in the middle of a section could separate the two.
 */
public final class PolicyIndexer {

    /** Both home wordings. A policy says which version applies to it (Domain.Policy.productVersion). */
    public static final List<String> WORDING_FILES = List.of("policy-wording-home-2024-v1.txt",
            "policy-wording-home-2025-v2.txt");

    // Metadata keys. Filters and citations use them, so they are constants, not typed twice.
    public static final String PRODUCT = "product";
    public static final String VERSION = "version";
    public static final String IN_FORCE_FROM = "inForceFrom";
    public static final String SECTION = "section";
    public static final String TITLE = "title";

    // First line: "... (product version HOME-2025-v2, in force from 1 March 2025)"
    private static final Pattern HEADER = Pattern.compile("product version (\\S+), in force from ([^)]+)\\)");
    private static final Pattern SECTION_LINE = Pattern.compile("^Section (\\d+) - (.+)$");
    private static final DateTimeFormatter UK_DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK);

    private PolicyIndexer() {
    }

    /** Chunks every wording file and adds the chunks to a new in-memory vector store. */
    public static SimpleVectorStore buildStore(EmbeddingModel embeddingModel) {
        SimpleVectorStore store = SimpleVectorStore.builder(embeddingModel).build();
        for (String file : WORDING_FILES) {
            // add(..) calls the embedding model once per chunk and keeps text + metadata + vector.
            store.add(chunk(file));
        }
        return store;
    }

    /** One Document per section. The metadata travels with the chunk into every search result. */
    public static List<Document> chunk(String fileName) {
        String text = read(fileName);
        Matcher header = HEADER.matcher(text);
        if (!header.find()) {
            throw new IllegalStateException(fileName + " has no 'product version ..., in force from ...' header");
        }
        String version = header.group(1);
        String inForceFrom = LocalDate.parse(header.group(2).trim(), UK_DATE).toString(); // ISO: sortable

        List<Document> chunks = new ArrayList<>();
        String sectionNo = null;
        String title = null;
        StringBuilder body = new StringBuilder();
        for (String line : text.split("\\R")) {
            Matcher section = SECTION_LINE.matcher(line.trim());
            if (section.matches()) {
                addChunk(chunks, version, inForceFrom, sectionNo, title, body);
                sectionNo = section.group(1);
                title = section.group(2);
                body.setLength(0);
            }
            else if (sectionNo != null && !line.isBlank()) {
                body.append(line.trim()).append(' ');
            }
        }
        addChunk(chunks, version, inForceFrom, sectionNo, title, body);
        return chunks;
    }

    private static void addChunk(List<Document> chunks, String version, String inForceFrom, String sectionNo,
            String title, StringBuilder body) {
        if (sectionNo == null) {
            return; // the header before Section 1
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(PRODUCT, version.substring(0, version.indexOf('-'))); // "HOME"
        metadata.put(VERSION, version);
        metadata.put(IN_FORCE_FROM, inForceFrom);
        metadata.put(SECTION, sectionNo);
        metadata.put(TITLE, title);
        // The section title goes into the TEXT too, so it is embedded and searchable ("Storm and flood").
        // The version does NOT: it is metadata, used for filtering and citing, not for similarity.
        chunks.add(Document.builder()
                .id(version + "#s" + sectionNo) // readable ids make citations checkable: "HOME-2025-v2#s5"
                .text("Section " + sectionNo + " - " + title + ": " + body.toString().trim())
                .metadata(metadata)
                .build());
    }

    private static String read(String fileName) {
        try {
            return new ClassPathResource("fixtures/" + fileName).getContentAsString(StandardCharsets.UTF_8);
        }
        catch (IOException e) {
            throw new UncheckedIOException("Cannot read fixture " + fileName, e);
        }
    }
}
