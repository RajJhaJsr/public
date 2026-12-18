package com.learn.claimdesk.p04_guardrails;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Domain.Policy;
import com.learn.claimdesk.core.Domain.Policyholder;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.p03_tooldesign.ToolResult;
import com.learn.claimdesk.p03_tooldesign.ToolResult.Category;

/**
 * The payout desk's own tools. approve_payout is reused from P3 (idempotent PayoutTools) and
 * get_claim from core ClaimTools. These tools know nothing about guardrails: ToolGuard wraps them.
 */
public class PayoutDeskTools {

    public record Verified(boolean verified, String policyholderId, String fullName, List<String> claimIds) {}

    public record Coverage(String claimId, String policyId, String productVersion, boolean covered, String reason,
            BigDecimal claimed, BigDecimal deductible, BigDecimal payable) {}

    /** A record as an outside system (garage, police) sends it: its own field names, formats and codes. */
    public record ExternalRecord(String system, String claimId, Map<String, Object> record) {}

    private final Escalation escalation;
    private final List<Policyholder> policyholders = Fixtures.policyholders();
    private final List<Claim> claims = Fixtures.claims();
    private final List<Policy> policies = Fixtures.policies();
    private final List<ExternalRecord> external = Fixtures.load("external-records.json", ExternalRecord[].class);

    public PayoutDeskTools(Escalation escalation) {
        this.escalation = escalation;
    }

    @Tool(name = "verify_policyholder", description = """
            Verify who the customer is from their full name and postcode. Required before any payout. \
            Example: {"fullName": "Grace Adeyemi", "postcode": "NE1 4XF"}. Returns the policyholder id and \
            their claim ids. If several people share the name and no postcode is given, it returns an \
            AMBIGUOUS error: ask the customer for their postcode, never guess.""")
    public ToolResult verifyPolicyholder(@ToolParam(description = "Full name as on the policy") String fullName,
            @ToolParam(description = "UK postcode, e.g. NE1 4XF; empty if the customer has not given it",
                    required = false) String postcode) {
        System.out.println("  [app runs tool] verify_policyholder(" + fullName + ", " + postcode + ")");
        List<Policyholder> named = policyholders.stream().filter(p -> p.fullName().equalsIgnoreCase(fullName.trim())).toList();
        if (named.isEmpty()) {
            return ToolResult.validation("No policyholder named '" + fullName + "'. Ask the customer to check the name.");
        }
        if (postcode == null || postcode.isBlank()) {
            // Say HOW MANY match, never WHO: the other people's details are not this customer's business.
            String why = named.size() > 1 ? "AMBIGUOUS: " + named.size() + " policyholders are named " + fullName + "."
                    : "A postcode is needed to verify " + fullName + ".";
            return new ToolResult(true, Category.VALIDATION, false, why + " Never guess or pick one.", null,
                    Map.of("matches", named.size()), "Ask the customer for their postcode, then call again.");
        }
        for (Policyholder p : named) {
            if (squash(p.postcode()).equals(squash(postcode))) {
                List<String> ids = claims.stream().filter(c -> c.policyholderId().equals(p.policyholderId()))
                        .map(Claim::claimId).toList();
                return ToolResult.ok(new Verified(true, p.policyholderId(), p.fullName(), ids),
                        "Verified. You may now look up or act on these claims.");
            }
        }
        return ToolResult.business("Name and postcode do not match.",
                "Those details don't match our records. Please check the postcode on your policy documents.");
    }

    @Tool(name = "check_coverage", description = """
            Check that a claim is covered by its policy: product matches, loss date inside the policy \
            dates. Returns covered (true/false), the deductible and the payable amount (claimed minus \
            deductible, capped at the cover limit). Required before any payout. Example: {"claimId": "CLM-1007"}.""")
    public ToolResult checkCoverage(@ToolParam(description = "Claim id, e.g. CLM-1007") String claimId) {
        System.out.println("  [app runs tool] check_coverage(" + claimId + ")");
        Claim claim = claims.stream().filter(c -> c.claimId().equals(claimId)).findFirst().orElse(null);
        if (claim == null) {
            return ToolResult.validation("No claim " + claimId + ". Claim ids look like CLM-1007.");
        }
        Policy policy = policies.stream().filter(p -> p.policyId().equals(claim.policyId())).findFirst().orElseThrow();
        boolean inDates = !claim.lossDate().isBefore(policy.effectiveFrom()) && !claim.lossDate().isAfter(policy.effectiveTo());
        boolean rightProduct = policy.product().equals(claim.type());
        boolean covered = inDates && rightProduct;
        String reason = !rightProduct ? "policy product " + policy.product() + " does not cover a " + claim.type() + " claim"
                : !inDates ? "loss date " + claim.lossDate() + " is outside the policy dates"
                : "loss on " + claim.lossDate() + " is inside " + policy.effectiveFrom() + " to " + policy.effectiveTo();
        BigDecimal payable = covered ? claim.claimedAmount().subtract(policy.deductible()).min(policy.coverLimit()).max(BigDecimal.ZERO)
                : BigDecimal.ZERO;
        return ToolResult.ok(new Coverage(claimId, policy.policyId(), policy.productVersion(), covered, reason,
                claim.claimedAmount(), policy.deductible(), payable), covered ? "Pay at most the payable amount." : "Do not pay.");
    }

    @Tool(name = "escalate_to_adjuster", description = """
            Hand the case to a human adjuster. Use it when the customer asks for a person, when the \
            request is outside policy (e.g. matching another insurer's offer), or when you cannot make \
            progress. The adjuster cannot see this chat, so fill EVERY field of the summary. \
            reasonCode is one of CUSTOMER_REQUEST, POLICY_GAP, NO_PROGRESS.""")
    public ToolResult escalateToAdjuster(@ToolParam(description = "CUSTOMER_REQUEST, POLICY_GAP or NO_PROGRESS") String reasonCode,
            @ToolParam(description = "Stand-alone summary for the adjuster") Escalation.HandoffSummary summary) {
        System.out.println("  [app runs tool] escalate_to_adjuster(" + reasonCode + ", " + summary.claimId() + ")");
        try {
            Escalation.Ticket ticket = escalation.open(reasonCode, summary, "agent(model-initiated)");
            return ToolResult.ok(Map.of("ticketId", ticket.ticketId()), "Tell the customer an adjuster will contact them.");
        }
        catch (IllegalArgumentException incomplete) {
            return ToolResult.validation(incomplete.getMessage());
        }
    }

    @Tool(name = "get_repair_job", description = """
            The garage's job record for a MOTOR claim: job reference, garage, repair status and dates, \
            invoice total. Example: {"claimId": "CLM-1002"}.""")
    public ToolResult getRepairJob(@ToolParam(description = "Claim id, e.g. CLM-1002") String claimId) {
        return externalRecord("GARAGE", claimId);
    }

    @Tool(name = "get_police_report", description = """
            The police record for a claim: crime reference, force, when it was reported and its outcome. \
            Example: {"claimId": "CLM-1005"}.""")
    public ToolResult getPoliceReport(@ToolParam(description = "Claim id, e.g. CLM-1005") String claimId) {
        return externalRecord("POLICE", claimId);
    }

    /** Raw data, as the outside system sent it. Cleaning it is the after-hook's job, not this tool's. */
    private ToolResult externalRecord(String system, String claimId) {
        System.out.println("  [app runs tool] " + system.toLowerCase(Locale.ROOT) + " system lookup(" + claimId + ")");
        return external.stream().filter(r -> r.system().equals(system) && r.claimId().equals(claimId)).findFirst()
                .map(r -> ToolResult.ok(r.record(), null))
                .orElseGet(() -> ToolResult.ok(List.of(), "No " + system.toLowerCase(Locale.ROOT) + " record for " + claimId + "."));
    }

    private static String squash(String postcode) {
        return postcode.replace(" ", "").toUpperCase(Locale.ROOT);
    }
}
