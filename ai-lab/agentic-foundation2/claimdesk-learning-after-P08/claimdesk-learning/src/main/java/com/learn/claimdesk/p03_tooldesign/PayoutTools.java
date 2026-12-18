package com.learn.claimdesk.p03_tooldesign;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.FaultInjector;
import com.learn.claimdesk.core.Fixtures;

/**
 * approve_payout moves money, so it must be safe to call twice.
 * <p>
 * Retries are normal in agents: the model retries a TRANSIENT error, ChatClient may replay a
 * call, a network timeout hides whether the payment happened. The idempotency key makes a repeat
 * harmless: the first call with a key pays; any later call with the same key returns the SAME
 * payout and pays nothing. The key must be made once per intended payout, never per attempt.
 * (P4 adds the guardrails: verification, coverage checks, limits, human approval.)
 */
public class PayoutTools {

    public record Payout(String payoutId, String claimId, BigDecimal amount, String idempotencyKey,
            boolean alreadyProcessed) {}

    private final Map<String, Claim> claims = new LinkedHashMap<>();
    private final Map<String, Payout> byKey = new LinkedHashMap<>();
    private final List<Payout> ledger = new ArrayList<>(); // money that actually left the bank
    private final FaultInjector faults;

    public PayoutTools(FaultInjector faults) {
        Fixtures.claims().forEach(c -> claims.put(c.claimId(), c));
        this.faults = faults;
    }

    @Tool(name = "approve_payout", description = """
            Pay an APPROVED claim. Example: {"claimId": "CLM-1006", "amount": 9800.00, \
            "idempotencyKey": "payout-CLM-1006-1"}. Make the idempotencyKey once per intended payment and \
            send the SAME key when you retry; a repeated key never pays twice. \
            Fails with BUSINESS if the claim is not APPROVED or the amount exceeds the amount claimed.""")
    public ToolResult approvePayout(@ToolParam(description = "Claim id, e.g. CLM-1006") String claimId,
            @ToolParam(description = "Amount in GBP, e.g. 9800.00") BigDecimal amount,
            @ToolParam(description = "Unique key for this payment, reused on retry") String idempotencyKey) {
        System.out.println("  [app runs tool] approve_payout(" + claimId + ", " + amount + ", " + idempotencyKey + ")");
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return ToolResult.validation("idempotencyKey is required, e.g. payout-" + claimId + "-1.");
        }
        if (amount == null || amount.signum() <= 0) {
            return ToolResult.validation("amount must be a positive number in GBP, e.g. 9800.00. You sent " + amount + ".");
        }
        Payout earlier = byKey.get(idempotencyKey);
        if (earlier != null) {
            // The repeat is answered from the record of the first call: same payout id, no new money.
            return ToolResult.ok(new Payout(earlier.payoutId(), earlier.claimId(), earlier.amount(),
                    idempotencyKey, true), "This payment was already made. Do not call again.");
        }
        Claim claim = claims.get(claimId);
        if (claim == null) {
            return ToolResult.validation("No claim " + claimId + ".");
        }
        if (!claim.status().equals("APPROVED")) {
            return ToolResult.business("Claim " + claimId + " has status " + claim.status()
                    + "; payouts need status APPROVED.", "We can only pay once your claim has been approved. "
                    + "It is at the '" + claim.status().toLowerCase().replace('_', ' ') + "' stage now.");
        }
        if (amount.compareTo(claim.claimedAmount()) > 0) {
            return ToolResult.business("Amount " + amount + " exceeds the claimed amount " + claim.claimedAmount() + ".",
                    "The payment can't be more than the amount claimed.");
        }

        Payout payout = new Payout("PAY-" + (7001 + ledger.size()), claimId, amount, idempotencyKey, false);
        ledger.add(payout);           // 1. the bank transfer happens...
        byKey.put(idempotencyKey, payout);
        try {
            faults.check("approve_payout"); // 2. ...then the reply is lost on the way back
        }
        catch (FaultInjector.FaultException e) {
            // The caller cannot know the money moved. Only the idempotency key makes the retry safe.
            return ToolResult.transientError("No reply from the payment service: " + e.getMessage()
                    + ". The payment may or may not have been made; retry with the SAME idempotencyKey.");
        }
        return ToolResult.ok(payout, "Tell the customer the payout id and amount.");
    }

    /** Every payment that was actually made. */
    public List<Payout> ledger() {
        return List.copyOf(ledger);
    }
}
