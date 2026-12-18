package com.learn.docling.mock;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * A rule-based stand-in for a real chat model: it answers by QUOTING the best-matching line of the
 * context that {@code QuestionAnswerAdvisor} pasted into the prompt. No API key, same answer every run.
 *
 * <p>The advisor's default template (spring-ai-vector-store-advisor 2.1.0) makes the user message:
 * <pre>
 *   {query}
 *
 *   Context information is below, surrounded by ---------------------
 *
 *   ---------------------
 *   {question_answer_context}            the retrieved chunks, joined by line breaks
 *   ---------------------
 *
 *   Given the context and provided history information and not prior knowledge, ...
 * </pre>
 * This model reads the question and the context back out of that text, scores every context line
 * (2 points per question word in the line, or in the line's table header for a table row; 1 per question
 * word in its section heading), and replies with the best line and the section it came from.
 *
 * <p>SIMULATION: a real model reads all retrieved chunks, combines facts and writes a sentence. This one
 * can only point at one line. If no line shares a word with the question, it says it can't answer,
 * which is what the template asks a real model to do too.
 */
public class ExtractiveChatModel implements ChatModel {

    static final String CANNOT_ANSWER = "I can't answer that from the claim documents.";
    private static final String MARKER = "---------------------";

    @Override
    public ChatResponse call(Prompt prompt) {
        String userText = prompt.getUserMessage().getText();
        // On Windows the advisor's rendered template uses \r\n line endings: normalise before parsing.
        String answer = answer(userText == null ? "" : userText.replace("\r\n", "\n"));
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(answer).build())));
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return ChatOptions.builder().model("extractive-mock").build();
    }

    static String answer(String userText) {
        int contextLabel = userText.indexOf("Context information is below");
        int start = userText.indexOf(MARKER + "\n", userText.indexOf(MARKER) + MARKER.length());
        int end = userText.lastIndexOf(MARKER);
        if (contextLabel < 0 || start < 0 || end <= start) {
            return CANNOT_ANSWER; // no retrieval happened: a real model would answer from memory here
        }
        Set<String> questionWords = new HashSet<>(HashingEmbeddingModel.words(userText.substring(0, contextLabel)));
        String context = userText.substring(start + MARKER.length() + 1, end);

        String bestLine = null;
        String bestSection = null;
        int bestScore = 0;
        String section = "";
        String tableHeader = "";
        String[] lines = context.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.startsWith("## ")) {
                section = line.substring(3).strip();
                continue;
            }
            if (!line.startsWith("|")) {
                tableHeader = ""; // left the table
            }
            if (line.isBlank() || isTableSeparator(line)) {
                continue;
            }
            if (line.startsWith("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
                tableHeader = line; // "| Item | Supplier | Amount (GBP) |": context for the rows, not an answer
                continue;
            }
            // A table row means nothing without its column headers, so they count as part of the row.
            int lineMatches = matches(line + " " + tableHeader, questionWords);
            if (lineMatches == 0) {
                continue;
            }
            // A line's section heading is part of its meaning too: "| Total | 4,200.00 |" under "Items claimed".
            int score = 2 * lineMatches + matches(section, questionWords);
            if (score > bestScore) {
                bestScore = score;
                bestLine = line.strip();
                bestSection = section;
            }
        }
        if (bestLine == null) {
            return CANNOT_ANSWER;
        }
        return bestLine + " [section: " + bestSection + "]";
    }

    /** A Markdown table's second line: |-----|-----|. */
    private static boolean isTableSeparator(String line) {
        return line.startsWith("|") && line.matches("^[|\\-\\s:]+$");
    }

    /** How many distinct question words the text contains. */
    private static int matches(String text, Set<String> questionWords) {
        int count = 0;
        for (String word : new HashSet<>(HashingEmbeddingModel.words(text))) {
            if (questionWords.contains(word)) {
                count++;
            }
        }
        return count;
    }
}
