package com.learn.claimdesk.core;

import java.util.Map;

import org.springframework.ai.chat.metadata.Usage;

/**
 * cost = input tokens x input price + output tokens x output price.
 * <p>
 * Prices are US dollars per million tokens (MTok). Each mock model is priced like the Claude
 * tier it stands in for, from Anthropic's price list cached in November 2026. Prices change:
 * check the live pricing page before you quote them to anyone.
 */
public final class CostCalculator {

    public record Price(double inputPerMTok, double outputPerMTok) {
    }

    private static final Map<String, Price> PRICES = Map.of(
            "mock-haiku", new Price(0.10, 0.50),   // like Claude Haiku 5.5: fast, cheap triage
            "mock-sonnet", new Price(2.00, 10.00), // like Claude Sonnet 5.5: everyday work
            "mock-opus", new Price(4.00, 20.00));  // like Claude Opus 5.5: hardest reasoning

    private CostCalculator() {
    }

    public static Price priceOf(String model) {
        Price price = PRICES.get(model);
        if (price == null) {
            throw new IllegalArgumentException("No price for model '" + model + "'. Known: " + PRICES.keySet());
        }
        return price;
    }

    public static double cost(String model, long inputTokens, long outputTokens) {
        Price price = priceOf(model);
        // Output tokens cost 5x input on every tier: long answers are the expensive part.
        return inputTokens * price.inputPerMTok() / 1_000_000 + outputTokens * price.outputPerMTok() / 1_000_000;
    }

    public static double cost(String model, Usage usage) {
        return cost(model, usage.getPromptTokens(), usage.getCompletionTokens());
    }
}
