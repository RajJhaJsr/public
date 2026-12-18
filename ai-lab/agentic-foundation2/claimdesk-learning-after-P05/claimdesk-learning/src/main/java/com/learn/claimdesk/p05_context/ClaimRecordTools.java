package com.learn.claimdesk.p05_context;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Domain.Policy;
import com.learn.claimdesk.core.Fixtures;

/**
 * A tool that returns what a real claims system returns: the WHOLE record, 40 fields, most of
 * them internal (reserves, ledger codes, audit columns). Useful to the back office, noise to
 * the model, and expensive: every field is re-sent on every later call. {@link ResultTrimmer}
 * cuts it to what the conversation needs.
 */
public class ClaimRecordTools {

    private final List<Claim> claims = Fixtures.claims();
    private final List<Policy> policies = Fixtures.policies();

    @Tool(name = "get_claim_record", description = """
            The full claims-system record for one claim: status, dates, amounts, next step, policy and \
            internal fields. Example: {"claimId": "CLM-1001"}.""")
    public Map<String, Object> getClaimRecord(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId) {
        System.out.println("  [app runs tool] get_claim_record(" + claimId + ")");
        Claim c = claims.stream().filter(x -> x.claimId().equals(claimId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No claim " + claimId));
        Policy p = policies.stream().filter(x -> x.policyId().equals(c.policyId())).findFirst().orElseThrow();
        int n = Integer.parseInt(claimId.substring(4)); // a number to vary the made-up internal values
        Map<String, Object> r = new LinkedHashMap<>();
        // 12 fields the customer could care about
        r.put("claimId", c.claimId());
        r.put("policyholderId", c.policyholderId());
        r.put("policyId", c.policyId());
        r.put("type", c.type());
        r.put("description", c.description());
        r.put("lossDate", c.lossDate().toString());
        r.put("reportedOn", c.reportedOn().toString());
        r.put("status", c.status());
        r.put("statusSince", c.statusSince().toString());
        r.put("claimedAmount", c.claimedAmount());
        r.put("paidAmount", c.paidAmount());
        r.put("nextStep", c.nextStep());
        // 3 from the policy
        r.put("productVersion", p.productVersion());
        r.put("deductible", p.deductible());
        r.put("coverLimit", p.coverLimit());
        // 25 internal fields: real systems are full of these
        r.put("internalRef", "KM-" + (880000 + n));
        r.put("branchCode", "BR-LDS-04");
        r.put("handlerId", "H-" + (2200 + n % 97));
        r.put("handlerTeam", c.type().equals("HOME") ? "Home Claims North" : "Motor Claims North");
        r.put("channel", "WEB");
        r.put("createdBy", "web-portal");
        r.put("createdAt", c.reportedOn() + "T08:14:22Z");
        r.put("lastModifiedBy", "svc-status-sync");
        r.put("lastModifiedAt", c.statusSince() + "T16:02:51Z");
        r.put("reserveAmount", c.claimedAmount());
        r.put("reserveCurrency", "GBP");
        r.put("fraudScore", 0.07);
        r.put("fraudRulesHit", List.of());
        r.put("slaTargetDays", 20);
        r.put("slaBreached", false);
        r.put("regulatoryFlag", "NONE");
        r.put("complaintOpen", false);
        r.put("vulnerableCustomer", false);
        r.put("contactPreferenceCode", "EM");
        r.put("languageCode", "en-GB");
        r.put("riskPostcode", "LS6 2AB");
        r.put("riskAddressLine1", "Flat " + n % 9);
        r.put("subrogationPotential", false);
        r.put("salvageExpected", false);
        r.put("reinsuranceTreaty", "QS-2026-" + c.type().charAt(0));
        return r;
    }
}
