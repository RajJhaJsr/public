package com.example.review;

import com.example.review.core.Domain.CaseDocuments;

import java.util.*;

import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.metadata.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.*;
import org.springframework.ai.model.tool.*;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import reactor.core.publisher.Flux;

/**
 * A tiny model-driven read-only agent for contrast; workflows below do not need it.
 */
public final class AgentComparison {
    public static final class BusinessDocumentTools {
        private final CaseDocuments repo;

        public BusinessDocumentTools(CaseDocuments repo) {
            this.repo = repo;
        }

        @Tool(name = "read_business_document", description = "Read one procurement-case document by exact filename; no arbitrary filesystem access")
        public String read(@ToolParam(description = "Exact business-case document filename") String file) {
            return repo.file(file).numbered();
        }
    }

    public static ManualAgent.Outcome run(CaseDocuments repo) {
        var options = ToolCallingChatOptions.builder().toolCallbacks(List.of(ToolCallbacks.from(new BusinessDocumentTools(repo)))).build();
        var model = new ChatModel() {
            @Override
            public ChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                var results = prompt.getInstructions().stream().filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast).flatMap(m -> m.getResponses().stream()).toList();
                if (results.isEmpty()) return tool("read-1", "BusinessCase.md");
                if (results.size() == 1 && results.getFirst().responseData().contains("First-year approved budget ceiling"))
                    return tool("read-2", "VendorProposal.md");
                if (results.size() == 2 && results.getLast().responseData().contains("Quoted year-one total"))
                    return response(AssistantMessage.builder().content("The itemized first-year fees total $185,000, above the quoted $170,000 and the business case's $180,000 budget ceiling. Confirm the full price before approval.").build(), FinishReasonCategory.COMPLETED, "end_turn");
                return response(AssistantMessage.builder().content("Insufficient evidence").build(), FinishReasonCategory.COMPLETED, "end_turn");
            }

            @Override
            public Flux<ChatResponse> stream(Prompt p) {
                return Flux.defer(() -> Flux.just(call(p)));
            }
        };
        var prompt = new Prompt(List.of(new SystemMessage("Evaluate the vendor proposal against the business case using read-only document tools."), new UserMessage("Check the quoted first-year price against the approved budget")), options);
        return new ManualAgent(model, ToolCallingManager.builder().build()).run(prompt, ManualAgent.Budget.defaults());
    }

    private static ChatResponse tool(String id, String file) {
        return response(AssistantMessage.builder().content("").toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", "read_business_document", "{\"file\":\"" + file + "\"}"))).build(), FinishReasonCategory.TOOL_CALL, "tool_use");
    }

    private static ChatResponse response(AssistantMessage m, FinishReasonCategory category, String reason) {
        return new ChatResponse(List.of(new Generation(m, ChatGenerationMetadata.builder().finishReason(reason).finishReasonCategory(category).build())));
    }
}
