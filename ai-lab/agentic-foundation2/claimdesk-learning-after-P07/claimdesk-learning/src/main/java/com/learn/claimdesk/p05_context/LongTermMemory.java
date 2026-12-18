package com.learn.claimdesk.p05_context;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Facts about a CUSTOMER that outlive one conversation: how they want to be contacted, when
 * they are available, earlier claims. A session is one conversation; this is per policyholder,
 * in a plain JSON file, so it survives restarts and is easy to inspect (and to delete).
 * <p>
 * Recall is selective: only memories relevant to the current question go into the prompt.
 * Each memory has tags; "always" memories (contact preferences) go in every time, the others
 * only when a tag appears in the question. Real systems often use embeddings for this (P6);
 * keywords show the idea without hiding it.
 */
public class LongTermMemory {

    public record Memory(String text, List<String> tags, String learnedOn, String source) {}

    /** The file's shape: policyholder id -> memories. */
    public record MemoryFile(Map<String, List<Memory>> customers) {}

    public static final String POLICYHOLDER_KEY = "policyholderId"; // tool context key, set by the application

    private static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    private final Path file;
    private final Map<String, List<Memory>> customers = new LinkedHashMap<>();

    /** Loads the file if it exists. A new instance on the same file is what a restarted application sees. */
    public LongTermMemory(Path file) {
        this.file = file;
        try {
            if (Files.exists(file)) {
                customers.putAll(JSON.readValue(Files.readString(file), MemoryFile.class).customers());
            }
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void remember(String policyholderId, String text, List<String> tags, String source) {
        customers.computeIfAbsent(policyholderId, id -> new ArrayList<>())
                .add(new Memory(text, List.copyOf(tags), LocalDate.now().toString(), source));
        save();
        System.out.println("  [long-term memory] " + policyholderId + ": " + text + " " + tags);
    }

    public List<Memory> all(String policyholderId) {
        return List.copyOf(customers.getOrDefault(policyholderId, List.of()));
    }

    /** The memories worth putting in front of the model for this question. */
    public List<Memory> recall(String policyholderId, String question) {
        String words = question.toLowerCase(Locale.ROOT);
        List<Memory> relevant = new ArrayList<>();
        for (Memory memory : all(policyholderId)) {
            if (memory.tags().contains("always") || memory.tags().stream().anyMatch(words::contains)) {
                relevant.add(memory);
            }
        }
        return relevant;
    }

    /** The prompt block, or "" when nothing is relevant. */
    public String render(String policyholderId, String question) {
        List<Memory> relevant = recall(policyholderId, question);
        if (relevant.isEmpty()) {
            return "";
        }
        StringBuilder block = new StringBuilder("=== WHAT WE KNOW ABOUT THIS CUSTOMER (from earlier conversations) ===\n");
        relevant.forEach(m -> block.append("- ").append(m.text()).append(" (learned ").append(m.learnedOn()).append(")\n"));
        return block.append("=== END ===\n").toString();
    }

    /** The customer asked us to forget them: memory is personal data, so deleting it must be easy. */
    public void forget(String policyholderId) {
        customers.remove(policyholderId);
        save();
    }

    @Tool(name = "remember_about_customer", description = """
            Save a LASTING fact about the customer for future conversations: how they want to be \
            contacted, when they are available, needs we should know. Not for facts of one claim \
            (use record_case_fact). Tags decide when it is recalled: use "always" for contact \
            preferences, otherwise topic words. Example: {"text": "Prefers SMS to phone calls", "tags": ["always"]}.""")
    public String rememberAboutCustomer(@ToolParam(description = "One short fact, in plain words") String text,
            @ToolParam(description = "Lower-case tags, e.g. [\"visit\", \"assessor\"] or [\"always\"]") List<String> tags,
            ToolContext context) {
        // The application puts the signed-in customer's id in the tool context; the model cannot choose whose memory it writes.
        String policyholderId = (String) context.getContext().get(POLICYHOLDER_KEY);
        remember(policyholderId, text, tags, "chat");
        return "Saved.";
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, JSON.writeValueAsString(new MemoryFile(customers)));
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
