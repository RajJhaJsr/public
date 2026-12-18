package com.learn.claimdesk.p08_workflows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

import com.learn.claimdesk.core.Domain.ClosedDecision;
import com.learn.claimdesk.p08_workflows.Findings.Finding;
import com.learn.claimdesk.p08_workflows.Findings.StepResult;

/**
 * Prompt chaining: a WORKFLOW where code fixes the steps (coverage -> amount -> letter). Each step is one focused
 * model call with its own short system prompt, and each step's note is passed into the next step's message.
 * Predictable and easy to test, because the order never changes. It cannot answer a question its steps were not
 * designed for: for that, see {@link DynamicPlanner}.
 */
public class ReviewChain {

    public static final List<String> STEPS = List.of("coverage", "amount", "letter");

    /**
     * The policy schedule the COVERAGE step reads. The amount step never sees it: it only gets the excess the
     * coverage step chose. That dependency is why amount must run after coverage (see stage 2's sectioning).
     */
    static final String POLICY_SCHEDULE = """
            Policy schedule (Kestrel Mutual home and motor, 2026):
            - Escape of water (section 3): sudden escape covered; gradual leaks, seepage and worn seals are excluded (3.4). Excess 250.
            - Storm (section 4): wind gusts of 55 mph or more. Fences and gates covered only in a storm. Excess 100.
            - Glass (motor section 6): windscreen and windows. Excess 50.
            - Collision (motor section 7): accidental damage. Wear and tear and mechanical failure excluded (7.3). Excess 300.""";

    // One job per step. Short, focused prompts are the point of chaining: each call does one thing well.
    private static final Map<String, String> INSTRUCTIONS = Map.of(
            "coverage", "Decide which policy section applies and whether the outcome matches its wording. "
                    + "In carryForward, name the section and its excess for the next step.",
            "amount", "Check the payout arithmetic only: invoice total minus the excess named by the coverage step. "
                    + "Do not judge cover.",
            "letter", "Check the customer letter: it states the amount and how it was worked out, explains a decline "
                    + "in plain words, and gives the complaints route.");

    /** What the whole chain found, and the note each step passed on. */
    public record ChainResult(List<Finding> findings, List<String> notes) {
    }

    private final ChatModel model;

    public ReviewChain(ChatModel model) {
        this.model = model;
    }

    /** Runs coverage, then amount, then letter. Every step sees the notes of the steps before it. */
    public ChainResult review(ClosedDecision decision) {
        List<Finding> findings = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        for (String step : STEPS) {
            StepResult result = runStep(step, decision, notes);
            findings.addAll(result.findings());
            notes.add(step + ": " + result.carryForward()); // the chain's "glue": output N becomes input N+1
        }
        return new ChainResult(findings, notes);
    }

    /**
     * One step on its own. Public so stage 2 can run the steps in PARALLEL (sectioning), where each step gets
     * no earlier notes, and see what that costs.
     */
    public StepResult runStep(String step, ClosedDecision decision, List<String> earlierNotes) {
        String system = "ROLE: " + step + "-reviewer\nYou review one closed claim decision. "
                + INSTRUCTIONS.get(step) + "\nReport problems only; an empty findings list is a fine answer.";
        StringBuilder user = new StringBuilder(caseFile(decision));
        if (step.equals("coverage")) {
            user.append('\n').append(POLICY_SCHEDULE);
        }
        user.append("\n\nEarlier steps:\n").append(earlierNotes.isEmpty() ? "(none)" : String.join("\n", earlierNotes));
        // .entity() adds the JSON schema of StepResult to the message and parses the reply (P7, Option A).
        return ChatClient.create(model).prompt().system(system).user(user.toString()).call().entity(StepResult.class);
    }

    /** The decision as the reviewers see it. Plain labelled lines: easy for a model and for you to read. */
    public static String caseFile(ClosedDecision d) {
        return "Claim " + d.claimId() + " (" + d.decisionId() + "), " + d.type() + " / " + d.peril() + "\n"
                + "Customer: " + d.customerName() + "\n"
                + "What happened: " + d.description() + "\n"
                + "Loss date: " + d.lossDate() + ", decided " + d.decidedOn() + ", outcome " + d.outcome() + "\n"
                + "Paid: " + d.paidAmount() + " | invoice " + d.invoiceRef() + " from " + d.repairShop() + ": "
                + d.invoiceTotal() + "\n"
                + "Handler note: " + d.handlerNote() + "\n"
                + "Letter sent: " + d.letterText();
    }
}
