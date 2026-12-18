package com.learn.claimdesk.p02_loop;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Domain.ClaimDocument;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.core.tools.ClaimTools.PolicyholderResult;
import com.learn.claimdesk.p02_loop.NaiveLoops.StopRule;

/**
 * "What's happening with my claim?" One system prompt and one set of tools, answered four ways:
 * by the hand-written loop (stages 1-4), by the broken loops and a hard-coded sequence (stage 4),
 * and by ChatClient, whose ToolCallingAdvisor runs the loop for us (stage 5).
 */
public class ClaimStatusAgent {

    public static final String INSURER = "Kestrel Mutual";
    /** ChatClient's tool loop has its own safety net. Spring AI's default is 40 calls per tool per turn. */
    public static final int MAX_CALLS_PER_TOOL = 3;
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");

    private final ChatModel chatModel;
    private final ClaimTools claimTools;
    private final List<ToolCallback> toolCallbacks;
    private final String systemPrompt;
    private final ChatClient chatClient;

    public ClaimStatusAgent(ChatModel chatModel, ClaimTools claimTools) {
        this.chatModel = chatModel;
        this.claimTools = claimTools;
        // Each @Tool method becomes a ToolCallback: a ToolDefinition (name, description, JSON schema:
        // all the model ever sees) plus the code that parses the JSON arguments and calls the method.
        this.toolCallbacks = List.of(ToolCallbacks.from(claimTools));
        // Rendered once, so the hand-written loop and ChatClient send exactly the same system text.
        this.systemPrompt = PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/v1/claim-status-system.st"))
                .variables(Map.of("insurer", INSURER))
                .build()
                .render();
        // Registering our own ToolCallingAdvisor replaces the one ChatClient would add automatically.
        this.chatClient = ChatClient.builder(chatModel)
                .defaultAdvisors(ToolCallingAdvisor.builder()
                        .toolCallingManager(ToolCallingManager.builder().maxCallsPerTool(MAX_CALLS_PER_TOOL).build())
                        .build())
                .build();
    }

    /** What every run starts from: the system prompt and the customer's question. */
    public List<Message> startMessages(String question) {
        return List.of(new SystemMessage(systemPrompt), new UserMessage(question));
    }

    public List<ToolCallback> toolCallbacks() {
        return toolCallbacks;
    }

    /** Stage 1: one tool round trip, every step by hand. */
    public AgentLoop.Result askOneRoundTrip(String question) {
        return new AgentLoop(chatModel).oneRoundTripByHand(startMessages(question), toolCallbacks);
    }

    /** Stages 2-4: the model picks each step; our loop runs the tools until end_turn. */
    public AgentLoop.Result ask(String question) {
        return new AgentLoop(chatModel).run(startMessages(question), toolCallbacks);
    }

    /** Stage 4: the same question through one of the broken stop rules. */
    public String askWithNaiveLoop(StopRule rule, String question) {
        return new NaiveLoops(chatModel).run(rule, startMessages(question), toolCallbacks);
    }

    /**
     * Stage 4: a HARD-CODED sequence (a workflow): email, then the first claim, then its documents,
     * then a fixed sentence. No model picks the steps, so it is cheap, fast and predictable, but it
     * only answers the one question it was written for.
     */
    public String hardCodedAnswer(String question) {
        Matcher email = EMAIL.matcher(question);
        if (!email.find()) {
            return "Please tell us the email address on your policy.";
        }
        PolicyholderResult holder = claimTools.getPolicyholder(email.group());
        // The built-in assumption: "the first claim is the one they mean".
        Claim claim = claimTools.getClaim(holder.claims().get(0).claimId());
        List<ClaimDocument> documents = claimTools.listClaimDocuments(claim.claimId());
        return "Claim " + claim.claimId() + " (" + claim.description() + ") is " + claim.status() + " since "
                + claim.statusSince() + ". Documents on file: " + documents.size() + ".";
    }

    /** Stage 5: ChatClient's ToolCallingAdvisor runs the same loop; we only see the final reply. */
    public ChatResponse askWithChatClient(String question) {
        return chatClient.prompt()
                .system(systemPrompt)
                .user(question)
                .tools(claimTools) // the @Tool object itself; ChatClient makes the ToolCallbacks
                .call()
                .chatResponse();
    }
}
