package com.example.bankmemory;

import com.example.bankmemory.core.MockBank;

import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Trim BEFORE serializing results into the model's tool-response message.
 */
public final class BankingTools {
    private final MockBank bank;

    public BankingTools(MockBank bank) {
        this.bank = bank;
    }

    @Tool(name = "lookup_order_verbose", description = "Teaching-only baseline: return all order metadata, including irrelevant fields.")
    public Map<String, String> verbose(@ToolParam(description = "Order ID, e.g. ORD-100") String orderId) {
        return bank.verbose(orderId);
    }

    @Tool(name = "lookup_order", description = "Read only refund-relevant order facts: ID, amount, currency, transaction date, status, expectation, source version, observed time.")
    public Map<String, String> trimmed(@ToolParam(description = "Order ID, e.g. ORD-100") String orderId) {
        return MockBank.trim(bank.verbose(orderId));
    }
}
