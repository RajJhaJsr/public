package com.learn.claimdesk.core;

import java.util.List;

import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.DefaultToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;

/**
 * Which tool, if any, the model must call (added in P7). It stands for the Anthropic Messages API field
 * {@code tool_choice}: {@code {"type":"auto"}}, {@code {"type":"any"}}, {@code {"type":"tool","name":"..."}}
 * or {@code {"type":"none"}}.
 *
 * <p>Spring AI 2.1 has no portable tool-choice option; only provider options have one (for example
 * {@code AnthropicChatOptions.toolChoice}). So this small setting travels in the Prompt's options and
 * {@link MockChatModel} honours it the way the real API does: with ANY or TOOL the reply IS a tool call
 * (no text first), and the stop reason is tool_use.
 *
 * @param mode     AUTO (the model decides), ANY (must call one of the tools), TOOL (must call {@code toolName}),
 *                 NONE (must not call tools)
 * @param toolName only for TOOL
 */
public record ToolChoice(Mode mode, String toolName) {

    public enum Mode { AUTO, ANY, TOOL, NONE }

    public static final ToolChoice AUTO = new ToolChoice(Mode.AUTO, null);
    public static final ToolChoice ANY = new ToolChoice(Mode.ANY, null);
    public static final ToolChoice NONE = new ToolChoice(Mode.NONE, null);

    public static ToolChoice tool(String name) {
        return new ToolChoice(Mode.TOOL, name);
    }

    /** Options for a direct {@code ChatModel.call(prompt)}: the tools the model may see + the choice. */
    public static ToolCallingChatOptions options(ToolChoice choice, List<ToolCallback> tools) {
        return new Options(choice, tools);
    }

    /** The tool choice a Prompt carries; AUTO when it carries none (the API default too). */
    public static ToolChoice of(Prompt prompt) {
        return prompt.getOptions() instanceof Options options ? options.choice : AUTO;
    }

    /** Called by MockChatModel: checks a scripted reply obeys the choice, like the real API guarantees. */
    void enforce(String ruleName, List<MockRule.ToolCallSpec> calls) {
        String problem = switch (mode) {
            case AUTO -> null;
            case NONE -> calls.isEmpty() ? null : "tool_choice=none but the rule calls tools";
            case ANY -> calls.isEmpty() ? "tool_choice=any but the rule answers with text" : null;
            case TOOL -> calls.size() == 1 && calls.get(0).name().equals(toolName) ? null
                    : "tool_choice=tool(" + toolName + ") but the rule calls " + calls;
        };
        if (problem != null) {
            // A real API cannot break this rule, so a script that does is a bug in the script.
            throw new IllegalStateException("Rule \"" + ruleName + "\": " + problem);
        }
    }

    @Override
    public String toString() {
        return mode == Mode.TOOL ? "tool(" + toolName + ")" : mode.name().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * Spring AI's default tool-calling options plus one field. Meant for direct ChatModel calls: ChatClient
     * copies options through {@code mutate()}, which would drop the extra field.
     */
    private static final class Options extends DefaultToolCallingChatOptions {

        private final ToolChoice choice;

        private Options(ToolChoice choice, List<ToolCallback> tools) {
            super(tools, null, MockChatModel.DEFAULT_MODEL, null, 2048, null, null, null, null, null);
            this.choice = choice;
        }
    }
}
