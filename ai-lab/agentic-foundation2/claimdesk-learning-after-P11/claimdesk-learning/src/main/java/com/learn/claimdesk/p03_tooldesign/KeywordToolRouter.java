package com.learn.claimdesk.p03_tooldesign;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import com.learn.claimdesk.core.MockRule.ToolCallSpec;

import tools.jackson.databind.json.JsonMapper;

/**
 * SIMULATION of how a model picks a tool. A real model reads every tool's name and description
 * and matches them to the request by MEANING; nobody can show you its reasoning step by step.
 * This router matches by visible keyword overlap instead, so you can see why each tool wins:
 * <pre>
 *   each request word found in the tool NAME            +2
 *   ... else found in a normal description sentence     +1
 *   ... else found only in a "do NOT use" sentence      -2   (boundaries push the wrong tool away)
 *   each tool-name word in an "always ..." system line  +3   (a system prompt can override everything)
 *   tie: the tool listed first wins                          (the model has to guess)
 * </pre>
 * It shows the same failure modes as real models (vague names, overlapping tools, a pushy system
 * prompt) but it is far dumber: no synonyms, no context. Real models misroute less, not never.
 */
public final class KeywordToolRouter {

    public record Score(String tool, int points, List<String> why) {
    }

    // Words that every tool shares (or that carry no meaning) cannot separate tools, so they are ignored.
    private static final Set<String> STOPWORDS = Set.of("a", "an", "the", "is", "are", "was", "of", "for", "on",
            "in", "to", "and", "or", "my", "me", "i", "you", "your", "we", "our", "it", "its", "this", "that", "what",
            "which", "how", "do", "does", "did", "have", "has", "had", "be", "with", "from", "by", "at", "as", "any",
            "can", "please", "claim", "clm", "doc", "id", "e", "g", "input", "example", "use", "one", "get", "give",
            "tell", "there", "about", "them", "s", "t", "much", "many", "when", "where", "who", "yet", "anything", "been");
    private static final Pattern CLAIM_ID = Pattern.compile("CLM-\\d{4}");
    private static final Pattern DOC_ID = Pattern.compile("DOC-\\d{4}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private KeywordToolRouter() {
    }

    /** Used by the mock's rule: read the Prompt like a model would, return the tool call it makes. */
    public static ToolCallSpec pick(Prompt prompt) {
        String request = prompt.getUserMessage().getText();
        List<ToolDefinition> tools = new ArrayList<>();
        if (prompt.getOptions() instanceof ToolCallingChatOptions options && options.getToolCallbacks() != null) {
            for (ToolCallback tool : options.getToolCallbacks()) {
                tools.add(tool.getToolDefinition());
            }
        }
        if (tools.isEmpty()) {
            throw new IllegalStateException("The prompt carries no tools to choose from");
        }
        String best = rank(request, prompt.getSystemMessage().getText(), tools).get(0).tool();
        ToolDefinition chosen = tools.stream().filter(t -> t.name().equals(best)).findFirst().orElseThrow();
        return new ToolCallSpec(best, arguments(chosen, request));
    }

    /** Every tool with its points, best first. The sort is stable: on a tie the earlier tool stays ahead. */
    public static List<Score> rank(String request, String systemPrompt, List<ToolDefinition> tools) {
        Set<String> asked = words(request);
        List<String> alwaysLines = new ArrayList<>();
        for (String line : sentences(systemPrompt == null ? "" : systemPrompt)) {
            if (line.toLowerCase(Locale.ROOT).contains("always")) {
                alwaysLines.add(line);
            }
        }
        List<Score> scores = new ArrayList<>();
        for (ToolDefinition tool : tools) {
            Set<String> name = words(tool.name().replace('_', ' '));
            Set<String> positive = new LinkedHashSet<>();
            Set<String> negative = new LinkedHashSet<>();
            for (String sentence : sentences(tool.description())) {
                boolean boundary = sentence.toLowerCase(Locale.ROOT).matches(".*\\b(not|never|don't)\\b.*");
                (boundary ? negative : positive).addAll(words(sentence));
            }
            int points = 0;
            List<String> why = new ArrayList<>();
            for (String word : asked) {
                if (name.contains(word)) {
                    points += 2;
                    why.add(word + "(name+2)");
                } else if (positive.contains(word)) {
                    points += 1;
                    why.add(word + "(desc+1)");
                } else if (negative.contains(word)) {
                    points -= 2;
                    why.add(word + "(not-for-2)");
                }
            }
            for (String line : alwaysLines) {
                for (String word : words(line)) {
                    if (name.contains(word)) {
                        points += 3;
                        why.add(word + "(system 'always'+3)");
                    }
                }
            }
            scores.add(new Score(tool.name(), points, why));
        }
        scores.sort(Comparator.comparingInt(Score::points).reversed());
        return scores;
    }

    /** Fills the arguments a model would copy from the request: ids, and the request itself as text. */
    static String arguments(ToolDefinition tool, String request) {
        Map<String, Object> args = new LinkedHashMap<>();
        String schema = tool.inputSchema();
        putFirst(args, schema, "claimId", CLAIM_ID.matcher(request));
        putFirst(args, schema, "documentId", DOC_ID.matcher(request));
        for (String textField : List.of("statement", "task", "url")) {
            if (schema.contains("\"" + textField + "\"")) {
                args.put(textField, request);
            }
        }
        return JSON.writeValueAsString(args);
    }

    private static void putFirst(Map<String, Object> args, String schema, String field, Matcher matcher) {
        if (schema.contains("\"" + field + "\"") && matcher.find()) {
            args.put(field, matcher.group());
        }
    }

    private static List<String> sentences(String text) {
        return List.of(text.split("(?<=[.!?])\\s+"));
    }

    /** Lower-case words, stop words removed, a plural "s" cut so "documents" matches "document". */
    static Set<String> words(String text) {
        Set<String> result = new LinkedHashSet<>();
        for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z]+")) {
            if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us")) {
                word = word.substring(0, word.length() - 1);
            }
            if (!word.isEmpty() && !STOPWORDS.contains(word)) {
                result.add(word);
            }
        }
        return result;
    }
}
