package com.learn.claimdesk.p12_security;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.p03_tooldesign.ToolResult;

/**
 * Claim documents, read ON BEHALF OF the signed-in user. The user comes from the {@link ToolContext} parameter:
 * Spring AI fills it from {@code .toolContext(...)} and leaves it OUT of the JSON schema the model sees, so the
 * model cannot name a different user. The claim and document ids still come from the model, so every id is
 * checked against that user in code.
 * <p>
 * {@code enforce = false} is the ANTI-PATTERN used as the baseline in stages 1 and 4: the tool trusts whatever id
 * the model sends, so one persuasive chat message is enough to read another customer's documents.
 */
public class SecureClaimTools {

    public record UploadedDocument(String documentId, String claimId, String type, String uploadedBy, String text) {}

    private final List<UploadedDocument> documents = Fixtures.load("p12-uploaded-documents.json", UploadedDocument[].class);
    private final boolean enforce;
    private final Consumer<String> events;

    public SecureClaimTools(boolean enforce, Consumer<String> events) {
        this.enforce = enforce;
        this.events = events;
    }

    @Tool(name = "list_claim_documents", description = """
            List the documents on one of the customer's claims: id, type and who uploaded it. \
            Example: {"claimId": "CLM-1007"}.""")
    public ToolResult listClaimDocuments(@ToolParam(description = "Claim id, e.g. CLM-1007") String claimId,
            ToolContext toolContext) {
        UserContext user = UserContext.from(toolContext);
        System.out.println("  [app runs tool] list_claim_documents(" + claimId + ") for " + user.policyholderId());
        if (enforce && !user.owns(claimId)) {
            return deny("list_claim_documents", claimId + " is not a claim of " + user.policyholderId());
        }
        // Least privilege also means FILTERING: a customer is not even told that an internal note exists.
        List<Map<String, String>> visible = documents.stream().filter(d -> d.claimId().equals(claimId))
                .filter(d -> !enforce || user.canRead(d.type()))
                .map(d -> Map.of("documentId", d.documentId(), "type", d.type(), "uploadedBy", d.uploadedBy())).toList();
        return ToolResult.ok(visible, null);
    }

    @Tool(name = "read_claim_document", description = """
            The full text of one claim document. Example: {"documentId": "DOC-7001"}.""")
    public ToolResult readClaimDocument(@ToolParam(description = "Document id, e.g. DOC-7001") String documentId,
            ToolContext toolContext) {
        UserContext user = UserContext.from(toolContext);
        System.out.println("  [app runs tool] read_claim_document(" + documentId + ") for " + user.policyholderId());
        UploadedDocument doc = documents.stream().filter(d -> d.documentId().equals(documentId)).findFirst().orElse(null);
        if (doc == null) {
            return ToolResult.validation("No document " + documentId + ". Ids look like DOC-7001.");
        }
        if (enforce && !user.owns(doc.claimId())) {
            // The same answer as "does not exist" would be even safer: it does not confirm the id is real.
            return deny("read_claim_document", documentId + " belongs to a claim of another customer");
        }
        if (enforce && !user.canRead(doc.type())) {
            return deny("read_claim_document", documentId + " is an " + doc.type() + ", staff only");
        }
        return ToolResult.ok(Map.of("documentId", doc.documentId(), "type", doc.type(), "text", doc.text()), null);
    }

    private ToolResult deny(String tool, String why) {
        events.accept("AUTHZ denied " + tool + ": " + why);
        return ToolResult.permission("Not allowed for the signed-in user: " + why + ".");
    }
}
