package com.learn.claimdesk.p05_context;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import com.learn.claimdesk.p04_guardrails.ToolGuard;

/**
 * Cuts a tool result down to the fields that matter BEFORE it enters the history.
 * <p>
 * Tool results grow the context fastest: a claims-system record has 40 fields, the question
 * needs 5, and the result is not sent once but with EVERY later call of the conversation
 * (the API is stateless, P1). Trimming at the source is cheaper and safer than hoping
 * compaction catches it later. The same wrapper idea as P4's ToolGuard after-hook.
 */
public final class ResultTrimmer {

    private ResultTrimmer() {
    }

    /** The tool, unchanged for the model, returning only {@code keep} (plus a count of what was left out). */
    public static ToolCallback keepOnly(ToolCallback tool, List<String> keep) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return tool.getToolDefinition();
            }

            @Override
            public ToolMetadata getToolMetadata() {
                return tool.getToolMetadata();
            }

            @Override
            public String call(String toolInput) {
                return trim(tool.call(toolInput), keep);
            }

            @Override
            public String call(String toolInput, ToolContext toolContext) {
                return trim(tool.call(toolInput, toolContext), keep);
            }
        };
    }

    /** Keeps the listed top-level fields, in that order. Says how many were left out, so the model knows more exists. */
    public static String trim(String json, List<String> keep) {
        if (json == null || !json.startsWith("{")) {
            return json; // not an object: leave it alone rather than break it
        }
        Map<String, Object> all = ToolGuard.parse(json);
        Map<String, Object> kept = new LinkedHashMap<>();
        for (String field : keep) {
            if (all.containsKey(field)) {
                kept.put(field, all.get(field));
            }
        }
        kept.put("omittedFieldCount", all.size() - kept.size());
        return ToolGuard.json(kept);
    }
}
