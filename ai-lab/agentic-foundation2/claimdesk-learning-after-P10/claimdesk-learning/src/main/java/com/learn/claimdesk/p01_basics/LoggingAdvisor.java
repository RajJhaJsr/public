package com.learn.claimdesk.p01_basics;

import java.util.Locale;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;

/**
 * An advisor wraps every ChatClient call, the way a servlet filter wraps every HTTP request:
 * code before {@code chain.nextCall(...)} sees the request, code after it sees the reply.
 * This one prints both and keeps running token totals.
 * (Spring AI also ships SimpleLoggerAdvisor, which logs at DEBUG level.)
 */
public class LoggingAdvisor implements CallAdvisor {

    private int calls;
    private long inputTokens;
    private long outputTokens;

    @Override
    public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
        calls++;
        System.out.println("[LoggingAdvisor] >>> request #" + calls + " with "
                + request.prompt().getInstructions().size() + " messages");
        for (Message message : request.prompt().getInstructions()) {
            System.out.println("[LoggingAdvisor]     " + message.getMessageType() + ": " + preview(message.getText()));
        }

        ChatClientResponse response = chain.nextCall(request); // like filterChain.doFilter(request, response)

        ChatResponse chatResponse = response.chatResponse();
        if (chatResponse != null && chatResponse.getResult() != null) {
            Usage usage = chatResponse.getMetadata().getUsage();
            inputTokens += usage.getPromptTokens();
            outputTokens += usage.getCompletionTokens();
            System.out.println("[LoggingAdvisor] <<< reply (" + chatResponse.getResult().getMetadata().getFinishReason()
                    + "): " + preview(chatResponse.getResult().getOutput().getText()));
            System.out.printf(Locale.ROOT, "[LoggingAdvisor]     this call in=%d out=%d | running total in=%d out=%d%n",
                    usage.getPromptTokens(), usage.getCompletionTokens(), inputTokens, outputTokens);
        }
        return response;
    }

    @Override
    public String getName() {
        return "LoggingAdvisor";
    }

    /**
     * Lower order = further out. ChatClient's own ToolCallingAdvisor sits at HIGHEST_PRECEDENCE + 300,
     * so order 0 puts us INSIDE it: we see every model round trip, not just the user's request.
     */
    @Override
    public int getOrder() {
        return 0;
    }

    public int calls() {
        return calls;
    }

    public long inputTokens() {
        return inputTokens;
    }

    public long outputTokens() {
        return outputTokens;
    }

    private static String preview(String text) {
        String flat = text == null ? "" : text.replace("\n", " / ");
        return flat.length() <= 90 ? flat : flat.substring(0, 87) + "...";
    }
}
