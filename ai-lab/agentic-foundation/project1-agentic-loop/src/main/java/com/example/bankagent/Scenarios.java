package com.example.bankagent;

import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import static com.example.bankagent.StubChatModel.*;

/**
 * Scripted decisions stand in for provider inference; the application loop remains generic.
 */
public final class Scenarios {
    private Scenarios() {
    }

    public static ChatResponse greeting(Prompt p) {
        return answer("Hello! I can help with account balances and payment status.");
    }

    public static ChatResponse balance(Prompt p) {
        if (results(p).isEmpty())
            return tools("I will check the balance.", tool("b1", "get_account_balance", "{\"accountId\":\"ACC-100\"}"));
        return answer("Balance result: " + result(p, "b1", "get_account_balance"));
    }

    public static ChatResponse sequential(Prompt p) {
        if (results(p).isEmpty()) return tools("", tool("s1", "get_primary_account", "{\"customerId\":\"CUS-002\"}"));
        if (results(p).size() == 1) {
            String account = result(p, "s1", "get_primary_account").strip();
            // Tool converter may encode the scalar as a JSON string. Accept only the exact fixture ID format.
            if (account.startsWith("\"") && account.endsWith("\""))
                account = account.substring(1, account.length() - 1);
            if (!account.matches("ACC-[0-9]+")) return answer("Account lookup did not produce a valid account ID.");
            return tools("", tool("s2", "get_account_balance", "{\"accountId\":\"" + account + "\"}"));
        }
        return answer("Balance result: " + result(p, "s2", "get_account_balance"));
    }

    public static ChatResponse multiple(Prompt p) {
        if (results(p).isEmpty()) return tools("", tool("m1", "get_account_balance", "{\"accountId\":\"ACC-100\"}"),
                tool("m2", "get_payment_status", "{\"paymentId\":\"PAY-900\"}"));
        return answer("Balance: " + result(p, "m1", "get_account_balance") + "; Payment: " + result(p, "m2", "get_payment_status"));
    }

    public static ChatResponse ambiguous(Prompt p) {
        if (results(p).isEmpty()) return tools("", tool("a1", "check_status", "{\"id\":\"PAY-900\"}"));
        return answer("Incorrect scripted routing: " + result(p, "a1", "check_status"));
    }

    public static ChatResponse precise(Prompt p) {
        if (results(p).isEmpty()) return tools("", tool("a2", "get_payment_status", "{\"paymentId\":\"PAY-900\"}"));
        return answer("Correct scripted routing: " + result(p, "a2", "get_payment_status"));
    }

    public static ChatResponse runaway(Prompt p) {
        return tools("", tool("loop-" + results(p).size(), "get_account_balance", "{\"accountId\":\"ACC-100\"}"));
    }

    public static ChatResponse invalidTool(Prompt p) {
        return tools("", tool("x1", "transfer_funds", "{}"));
    }

    public static ChatResponse invalidAccount(Prompt p) {
        if (results(p).isEmpty()) return tools("", tool("e1", "get_account_balance", "{\"accountId\":\"ACC-999\"}"));
        return answer("Unable to retrieve balance: " + result(p, "e1", "get_account_balance"));
    }

    public static ChatResponse truncated(Prompt p) {
        return finish("Partial answer...", "max_tokens", FinishReasonCategory.TRUNCATED);
    }
}
