package com.learn.claimdesk.p05_context;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.MediaContent;
import org.springframework.ai.tokenizer.TokenCountEstimator;
import org.springframework.core.Ordered;

import com.learn.claimdesk.core.Tokens;

/**
 * Checks the size of every prompt BEFORE it is sent.
 * <p>
 * The context window holds input AND output, so the input limit is the window minus what we
 * reserve for the reply. A real API rejects an oversized request (and bills nothing), or a
 * prompt near the limit leaves no room for the answer and gets cut off (max_tokens, P1).
 * Failing fast here is clearer: the error says what to do (compact, trim, start fresh).
 * <p>
 * As an advisor it runs innermost, so it measures the final prompt: history, case facts,
 * memories and tool definitions included.
 */
public class TokenBudget implements BaseAdvisor {

    /** The Session API's compaction can count tokens our way (chars / 4), so all numbers agree. */
    public static final TokenCountEstimator ESTIMATOR = new TokenCountEstimator() {
        @Override
        public int estimate(String text) {
            return Tokens.estimate(text);
        }

        @Override
        public int estimate(MediaContent content) {
            return Tokens.estimate(content.getText());
        }

        @Override
        public int estimate(Iterable<MediaContent> contents) {
            int total = 0;
            for (MediaContent content : contents) {
                total += estimate(content);
            }
            return total;
        }
    };

    public record Check(int inputTokens, int limit) {
        public int percent() {
            return inputTokens * 100 / limit;
        }
    }

    public static class ExceededException extends RuntimeException {
        public ExceededException(Check check) {
            super("Prompt of " + check.inputTokens() + " tokens is over the input budget of " + check.limit()
                    + ". Compact the session, trim tool results, or start a fresh session with a summary.");
        }
    }

    private final int inputLimit;
    private final List<Check> checks = new ArrayList<>();

    /** @param contextWindow the model's whole window; @param reservedForOutput room kept for the reply */
    public TokenBudget(int contextWindow, int reservedForOutput) {
        this.inputLimit = contextWindow - reservedForOutput;
    }

    public Check check(Prompt prompt) {
        Check check = new Check(Tokens.estimateInput(prompt), inputLimit);
        checks.add(check);
        String warning = check.percent() >= 100 ? "  <- OVER: not sent" : check.percent() >= 80 ? "  <- close: compact soon" : "";
        System.out.printf("  [budget] %d / %d input tokens (%d%%)%s%n", check.inputTokens(), inputLimit, check.percent(), warning);
        return check;
    }

    public List<Check> checks() {
        return List.copyOf(checks);
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        Check check = check(request.prompt());
        if (check.inputTokens() > check.limit()) {
            throw new ExceededException(check);
        }
        return request;
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE - 100; // innermost: sees exactly what the model would get
    }
}
