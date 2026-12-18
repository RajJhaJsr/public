package com.learn.docling;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;

/**
 * Splits Docling's Markdown into chunks: one per heading section, so a chunk is one topic.
 *
 * <pre>
 *   ## Claim details             -> chunk claim-form.pdf#0  section "Claim details"
 *   Claim number: CLM-1001 ...
 *   ## Items claimed             -> chunk claim-form.pdf#1  section "Items claimed"
 *   | Item | Amount |               (a Markdown table stays inside its section, rows together)
 * </pre>
 *
 * Every chunk starts with its heading, so the chunk still says what it is about when it is retrieved
 * on its own. A section longer than {@link #MAX_CHARS} is cut at blank lines (paragraph boundaries).
 * This is plain Java on purpose: Docling already did the hard part (reading order, headings, tables).
 */
public class MarkdownChunker {

    static final int MAX_CHARS = 1500;

    public List<Document> chunk(String fileName, String markdown) {
        List<Document> chunks = new ArrayList<>();
        String heading = "(no heading)";
        StringBuilder body = new StringBuilder();
        for (String line : markdown.split("\\R")) {
            if (line.startsWith("<!--")) {
                continue; // Docling's "<!-- image -->" placeholders carry no text
            }
            if (line.matches("^#{1,6} .*")) {
                addSection(chunks, fileName, heading, body.toString());
                heading = line.replaceFirst("^#+ ", "").strip();
                body.setLength(0);
            }
            else {
                body.append(line).append('\n');
            }
        }
        addSection(chunks, fileName, heading, body.toString());
        return chunks;
    }

    private void addSection(List<Document> chunks, String fileName, String heading, String body) {
        if (body.isBlank()) {
            return; // e.g. the document title directly followed by the first sub-heading
        }
        for (String piece : splitAtParagraphs(body.strip())) {
            int index = chunks.size();
            chunks.add(Document.builder()
                    .id(fileName + "#" + index)
                    .text("## " + heading + "\n" + piece)
                    .metadata(Map.of("source", fileName, "section", heading, "chunk", index))
                    .build());
        }
    }

    private List<String> splitAtParagraphs(String text) {
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String paragraph : text.split("\\n\\s*\\n")) {
            if (!current.isEmpty() && current.length() + paragraph.length() > MAX_CHARS) {
                pieces.add(current.toString().strip());
                current.setLength(0);
            }
            current.append(paragraph).append("\n\n");
        }
        if (!current.isEmpty()) {
            pieces.add(current.toString().strip());
        }
        return pieces;
    }
}
