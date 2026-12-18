package com.example.p2.client;

import com.example.p2.common.ToolResult;

import java.util.*;

import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.json.JsonMapper;

public final class AgentDemo {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record Run(ManualAgent.Outcome outcome, StubChatModel model) {
    }

    public static Run run(ToolCallback callback, String paymentId, String requestId, boolean structured) {
        String name = callback.getToolDefinition().name();
        String args = JSON.writeValueAsString(Map.of("paymentId", paymentId, "requestId", requestId));
        var stub = new StubChatModel(prompt -> {
            if (StubChatModel.results(prompt).isEmpty())
                return StubChatModel.tools("", StubChatModel.tool("lookup-1", name, args));
            String result = StubChatModel.result(prompt, "lookup-1", name);
            if (!structured) return StubChatModel.answer("Native MCP callback returned: " + result);
            var node = JSON.readTree(result);
            if (!node.path("isError").isBoolean()) throw new IllegalStateException("Expected structured result");
            if (node.path("isError").asBoolean())
                return StubChatModel.answer(node.path("error").path("message").asString());
            if (node.path("data").isEmpty()) return StubChatModel.answer("No matching payment found.");
            var row = node.path("data").get(0);
            return StubChatModel.answer("Payment " + row.path("paymentId").asString() + " is " + row.path("status").asString() + "; amount " + row.path("currency").asString() + " " + row.path("amount").asString());
        });
        var prompt = new Prompt(List.of(new SystemMessage("Use read-only payment tools; distinguish failures from empty results. Do not invent data."), new UserMessage("Check payment " + paymentId)), ToolCallingChatOptions.builder().toolCallbacks(callback).build());
        return new Run(new ManualAgent(stub, ToolCallingManager.builder().build()).run(prompt, ManualAgent.Budget.defaults()), stub);
    }
}
