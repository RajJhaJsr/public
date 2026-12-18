package com.learn.claimdesk.p04_guardrails;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.p03_tooldesign.ToolResult;
import com.learn.claimdesk.p03_tooldesign.ToolResult.Category;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wraps tools so code, not the prompt, enforces the money rules. Every call goes through:
 * <pre>
 *   model asks for a tool
 *     -> BEFORE hook   prerequisites done? the verified person owns the claim? amount allowed?
 *                      may BLOCK (structured error) or REDIRECT (escalate instead of paying)
 *     -> the real tool runs
 *     -> remember      record what this conversation has proven (verified id, payable amount)
 *     -> AFTER hook    clean the result (dates, status codes) before the model reads it
 * </pre>
 * One ToolGuard per conversation: its state is "what has succeeded in THIS chat". The state is
 * written only from real tool RESULTS, never from what the model says, so the model cannot claim
 * a step it did not do.
 */
public class ToolGuard {

    // USE_BIG_DECIMAL_FOR_FLOATS: amounts like 820.00 stay exact BigDecimals, never doubles.
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    private final String who; // the actor in the audit log
    private final PayoutPolicy policy;
    private final ApprovalStore approvals;
    private final Escalation escalation;
    private final AuditLog audit;
    private final ResultNormalizer normalizer = new ResultNormalizer();
    private final Map<String, Claim> claims = new HashMap<>();

    // Conversation state, proven by tool results
    private String verifiedPolicyholderId;
    private final Map<String, BigDecimal> payableByClaim = new HashMap<>();
    private final List<String> stepsDone = new ArrayList<>(); // for the handoff summary

    public ToolGuard(String conversationId, PayoutPolicy policy, ApprovalStore approvals, Escalation escalation,
            AuditLog audit) {
        this.who = "agent(" + conversationId + ")";
        this.policy = policy;
        this.approvals = approvals;
        this.escalation = escalation;
        this.audit = audit;
        Fixtures.claims().forEach(c -> claims.put(c.claimId(), c));
    }

    /** The same tools, same names and descriptions: the model cannot tell they are guarded. */
    public List<ToolCallback> wrap(List<ToolCallback> tools) {
        return tools.stream().map(tool -> (ToolCallback) new Guarded(tool)).toList();
    }

    String run(ToolCallback tool, String args) {
        return run(tool, args, null);
    }

    // toolContext passed through (P12): a guarded tool may need to know the signed-in user.
    String run(ToolCallback tool, String args, ToolContext toolContext) {
        String name = tool.getToolDefinition().name();
        String blocked = name.equals(PayoutPolicy.PAYOUT_TOOL) ? beforePayout(name, args) : null;
        if (blocked != null) {
            return blocked; // the real tool never runs
        }
        String result = tool.call(args, toolContext);
        remember(name, result);
        return normalizer.normalize(result);
    }

    /** The before-hook for approve_payout. Returns a blocking result, or null to let the call run. */
    private String beforePayout(String tool, String args) {
        String claimId = stringArg(args, "claimId");
        BigDecimal amount = amountArg(args);
        String what = tool + args;

        // 1. Prerequisite gate: the steps the prompt asks for, enforced.
        List<String> missing = new ArrayList<>();
        if (verifiedPolicyholderId == null) missing.add("verify_policyholder");
        if (!payableByClaim.containsKey(claimId)) missing.add("check_coverage for " + claimId);
        if (!missing.isEmpty()) {
            return block(what, "prerequisites missing: " + missing, new ToolResult(true, Category.VALIDATION, false,
                    "PREREQUISITE missing: " + missing + ". Payouts need a verified policyholder and a coverage check "
                            + "in this conversation.", null, null,
                    "Call " + String.join(", then ", missing) + ", then call approve_payout again."));
        }
        // 2. The verified person must own the claim: verifying as yourself does not unlock someone else's.
        Claim claim = claims.get(claimId);
        if (claim == null || !claim.policyholderId().equals(verifiedPolicyholderId)) {
            return block(what, claimId + " does not belong to verified " + verifiedPolicyholderId,
                    ToolResult.permission(claimId + " is not a claim of the verified policyholder."));
        }
        // 3. Never pay more than the coverage check said is payable.
        BigDecimal payable = payableByClaim.get(claimId);
        if (amount.compareTo(payable) > 0) {
            return block(what, "amount " + amount + " exceeds payable " + payable, ToolResult.business(
                    "Amount " + amount + " exceeds the payable amount " + payable + " from check_coverage.",
                    "The most we can pay on this claim is GBP " + payable + "."));
        }
        // 4. Route by amount (PayoutPolicy).
        PayoutPolicy.Decision decision = policy.decide(amount);
        if (decision.route() == PayoutPolicy.Route.ESCALATE) {
            // REDIRECT: instead of paying, open an adjuster ticket with a summary built from facts code holds.
            Escalation.Ticket ticket = escalation.open("PAYOUT_OVER_LIMIT", handoff(claim, amount, decision), "system:tool-guard");
            return block(what, decision.reason() + "; routed to " + ticket.ticketId(), new ToolResult(true,
                    Category.BUSINESS, false, "BLOCKED_BY_POLICY: " + decision.reason() + ". Escalated as "
                            + ticket.ticketId() + ".",
                    "This payment is above what I can approve, so I've passed it to an adjuster (reference "
                            + ticket.ticketId() + "). They will contact you within 2 working days.",
                    Map.of("ticketId", ticket.ticketId()), "Do not retry or split the payment. Give the customer the reference."));
        }
        if (decision.route() == PayoutPolicy.Route.NEEDS_APPROVAL && !approvals.consumeApproval(claimId, amount)) {
            // Normally the run pauses before we get here (PayoutPolicy.confirmationPolicy). This catches
            // any path that forgot to ask: defence in depth.
            return block(what, decision.reason() + "; no approval on record",
                    ToolResult.permission("Payout needs an adjuster's approval and none is on record."));
        }
        audit.record(who, what, AuditLog.Outcome.ALLOWED, decision.reason() + "; prerequisites met");
        return null;
    }

    private String block(String what, String why, ToolResult result) {
        audit.record(who, what, AuditLog.Outcome.BLOCKED, why);
        return json(result);
    }

    /** Records what a successful tool result proves. Errors prove nothing. */
    @SuppressWarnings("unchecked")
    private void remember(String tool, String result) {
        if (result == null || !result.startsWith("{")) return;
        Map<String, Object> parsed = parse(result);
        if (Boolean.TRUE.equals(parsed.get("isError")) || !(parsed.get("data") instanceof Map<?, ?> raw)) return;
        Map<String, Object> data = (Map<String, Object>) raw;
        if (tool.equals("verify_policyholder") && Boolean.TRUE.equals(data.get("verified"))) {
            verifiedPolicyholderId = (String) data.get("policyholderId");
            stepsDone.add("Verified policyholder " + verifiedPolicyholderId + " by name and postcode");
        }
        if (tool.equals("check_coverage") && Boolean.TRUE.equals(data.get("covered"))) {
            BigDecimal payable = new BigDecimal(String.valueOf(data.get("payable")));
            payableByClaim.put((String) data.get("claimId"), payable);
            stepsDone.add("Checked coverage for " + data.get("claimId") + ": covered, payable GBP " + payable);
        }
    }

    private Escalation.HandoffSummary handoff(Claim claim, BigDecimal amount, PayoutPolicy.Decision decision) {
        List<String> actions = new ArrayList<>(stepsDone);
        actions.add("Payout of GBP " + amount + " blocked by policy before any money moved");
        return new Escalation.HandoffSummary(claim.policyholderId(), claim.claimId(),
                "Customer asked for payment of approved " + claim.type() + " claim: " + claim.description(),
                "Payout " + decision.reason() + " (PayoutPolicy)",
                "claimed GBP " + claim.claimedAmount() + "; payable GBP " + payableByClaim.get(claim.claimId())
                        + " after deductible; requested GBP " + amount,
                actions, "Review the estimate and approve or adjust the GBP " + amount + " payout, then tell the customer");
    }

    // ------------------------------------------------------------------ small JSON helpers (also used by P04 classes)

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parse(String json) {
        return JSON.readValue(json, Map.class);
    }

    public static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    public static String stringArg(String argsJson, String name) {
        Object value = parse(argsJson).get(name);
        return value == null ? null : value.toString();
    }

    public static BigDecimal amountArg(String argsJson) {
        return new BigDecimal(String.valueOf(parse(argsJson).get("amount")));
    }

    /** The wrapper Spring AI sees. It delegates the definition and metadata, and routes calls through the guard. */
    private final class Guarded implements ToolCallback {
        private final ToolCallback delegate;

        Guarded(ToolCallback delegate) {
            this.delegate = delegate;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            return run(delegate, toolInput);
        }

        @Override
        public String call(String toolInput, ToolContext toolContext) {
            return run(delegate, toolInput, toolContext);
        }
    }
}
