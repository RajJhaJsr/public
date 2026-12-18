package com.learn.claimdesk.p06_retrieval;

import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.core.io.ClassPathResource;

/**
 * "Is storm damage to my fence covered?" answered with agentic RAG. ChatClient runs the tool loop
 * (its built-in ToolCallingAdvisor, P2); the model decides when to call search_policy_wording and with
 * which query. After the loop, code checks the citations ({@link CoverageAnswer#check}) before
 * anything reaches the customer.
 */
public class CoverageAssistant {

    private final ChatClient client;
    private final PolicySearchTool searchTool;

    public CoverageAssistant(ChatModel model, PolicySearchTool searchTool, String policyholderId) {
        this.searchTool = searchTool;
        // In a real app the policyholder id comes from the login, never from what the user types.
        String system = PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/v1/coverage-system.st"))
                .variables(Map.of("insurer", "Kestrel Mutual", "policyholderId", policyholderId))
                .build().render();
        this.client = ChatClient.builder(model).defaultSystem(system).defaultTools(searchTool).build();
    }

    /** One question, one turn. Returns the checked answer; send {@code replyToSend()}, never the raw reply. */
    public CoverageAnswer ask(String question) {
        searchTool.reset(); // citations are checked against THIS turn's searches only
        String reply = client.prompt().user(question).call().content();
        CoverageAnswer answer = CoverageAnswer.check(reply == null ? "" : reply, searchTool.retrieved());
        System.out.print(answer.explain());
        System.out.println("  SENT TO CUSTOMER: " + answer.replyToSend().replace("\n", "\n                    "));
        return answer;
    }
}
