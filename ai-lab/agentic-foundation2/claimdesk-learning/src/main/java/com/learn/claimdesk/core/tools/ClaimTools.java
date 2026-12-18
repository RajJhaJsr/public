package com.learn.claimdesk.core.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Domain.ClaimDocument;
import com.learn.claimdesk.core.Domain.Policyholder;
import com.learn.claimdesk.core.Fixtures;

/**
 * Read-only claim tools over the JSON fixtures: real Java methods, only the model is fake.
 * <p>
 * The model never sees this code. It sees only each tool's name, description and JSON input
 * schema (generated from the parameters). So the description is the tool's whole manual: what it
 * does, the input format with an example, and when NOT to use it.
 */
public class ClaimTools {

    /** What get_policyholder returns: the person plus one line per claim, so the model can pick one. */
    public record PolicyholderResult(String policyholderId, String fullName, String email,
            List<ClaimSummary> claims) {
    }

    public record ClaimSummary(String claimId, String type, String description) {
    }

    private final List<Policyholder> policyholders;
    private final List<Claim> claims;
    private final List<ClaimDocument> documents;
    private final List<String> callLog = new ArrayList<>();

    public ClaimTools() {
        this(Fixtures.policyholders(), Fixtures.claims(), Fixtures.claimDocuments());
    }

    public ClaimTools(List<Policyholder> policyholders, List<Claim> claims, List<ClaimDocument> documents) {
        this.policyholders = policyholders;
        this.claims = claims;
        this.documents = documents;
    }

    @Tool(name = "get_policyholder", description = """
            Find a policyholder by the email address on their policy. Returns the policyholder id, \
            name, and one line per claim (claim id, MOTOR or HOME, short description). \
            Input example: {"email": "jane.doe@example.com"}. \
            Use it first when the customer gives an email but no claim id. \
            Do not use it for a claim's status or documents: use get_claim or list_claim_documents.""")
    public PolicyholderResult getPolicyholder(
            @ToolParam(description = "Email address on the policy, e.g. jane.doe@example.com") String email) {
        log("get_policyholder", email);
        Policyholder holder = policyholders.stream()
                .filter(p -> p.email().equalsIgnoreCase(email.trim()))
                .findFirst()
                // An exception is fine here: ToolCallingManager turns it into a tool result for the model.
                .orElseThrow(() -> new IllegalArgumentException("No policyholder with email '" + email + "'."));
        List<ClaimSummary> summaries = new ArrayList<>();
        for (Claim claim : claims) {
            if (claim.policyholderId().equals(holder.policyholderId())) {
                summaries.add(new ClaimSummary(claim.claimId(), claim.type(), claim.description()));
            }
        }
        return new PolicyholderResult(holder.policyholderId(), holder.fullName(), holder.email(), summaries);
    }

    @Tool(name = "get_claim", description = """
            Get one claim by its claim id: status and the date it entered that status, type, description, \
            loss date, amounts claimed and paid, and the next step. \
            Input example: {"claimId": "CLM-1001"}. Claim ids are CLM- followed by four digits. \
            Use it whenever the question is where a claim stands. \
            It does not list documents: use list_claim_documents for that.""")
    public Claim getClaim(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId) {
        log("get_claim", claimId);
        return findClaim(claimId);
    }

    @Tool(name = "list_claim_documents", description = """
            List the documents we have received for one claim: document id, type (CLAIM_FORM, PHOTOS, \
            REPAIR_INVOICE, POLICE_REPORT, ADJUSTER_NOTE), title and date received. \
            Input example: {"claimId": "CLM-1001"}. \
            Use it when the customer asks what we have or what is still missing. \
            Returns titles only, not what the documents say. An empty list means none received yet.""")
    public List<ClaimDocument> listClaimDocuments(@ToolParam(description = "Claim id, e.g. CLM-1001") String claimId) {
        log("list_claim_documents", claimId);
        Claim claim = findClaim(claimId); // fail on an unknown id rather than return a misleading empty list
        List<ClaimDocument> found = new ArrayList<>();
        for (ClaimDocument document : documents) {
            if (document.claimId().equals(claim.claimId())) {
                found.add(document);
            }
        }
        return found;
    }

    /** Every tool call the application ran, in order, e.g. "get_claim(CLM-1001)". */
    public List<String> callLog() {
        return List.copyOf(callLog);
    }

    private Claim findClaim(String claimId) {
        String wanted = claimId.trim().toUpperCase(Locale.ROOT);
        return claims.stream()
                .filter(c -> c.claimId().equals(wanted))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No claim with id '" + claimId
                        + "'. Claim ids are CLM- followed by four digits, e.g. CLM-1001."));
    }

    private void log(String tool, String argument) {
        callLog.add(tool + "(" + argument + ")");
        // Printed between the model-call blocks: this is the APP running the method, not the model.
        System.out.println("  [app runs tool] " + tool + "(" + argument + ")");
    }
}
