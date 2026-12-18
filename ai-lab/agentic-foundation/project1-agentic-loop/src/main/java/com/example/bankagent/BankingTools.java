package com.example.bankagent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** Real local Java tool execution against fictional read-only bank data. Per-demo instance. */
public class BankingTools {
    private final List<String> invocations = new ArrayList<>();
    private final Map<String,String> accounts = Map.of("CUS-001", "ACC-100", "CUS-002", "ACC-200");
    private final Map<String,Integer> balances = Map.of("ACC-100", 12500, "ACC-200", 7300);

    @Tool(name = "get_primary_account", description = "Resolve a customer ID to their primary account ID. Use only for CUS-prefixed customer IDs, e.g. CUS-001. Returns the account ID; never returns a balance or transaction status.")
    public String primaryAccount(@ToolParam(description = "Customer ID, e.g. CUS-001") String customerId) {
        invocations.add("get_primary_account:" + customerId);
        String account = accounts.get(customerId);
        if (account == null) throw new IllegalArgumentException("Unknown customer ID");
        return account;
    }

    @Tool(name = "get_account_balance", description = "Retrieve available balance in INR for an ACC-prefixed account ID, e.g. ACC-100. Use for how much money is available, not for payment tracking. Resolve a customer ID first if no account ID is known.")
    public Balance accountBalance(@ToolParam(description = "Account ID, e.g. ACC-100; not a customer ID") String accountId) {
        invocations.add("get_account_balance:" + accountId);
        Integer amount = balances.get(accountId);
        if (amount == null) throw new IllegalArgumentException("Unknown account ID");
        return new Balance(accountId, amount, "INR");
    }

    @Tool(name = "get_payment_status", description = "Track a single payment using its PAY-prefixed payment ID, e.g. PAY-900. Returns payment processing status only. Do not use for account balances or customer lookup.")
    public Payment paymentStatus(@ToolParam(description = "Payment ID, e.g. PAY-900") String paymentId) {
        invocations.add("get_payment_status:" + paymentId);
        if (!"PAY-900".equals(paymentId)) throw new IllegalArgumentException("Unknown payment ID");
        return new Payment(paymentId, "SETTLED");
    }

    public List<String> invocations() { return List.copyOf(invocations); }
    public record Balance(String accountId, int availableAmount, String currency) {}
    public record Payment(String paymentId, String status) {}
}
