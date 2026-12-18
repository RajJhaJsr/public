package com.learn.claimdesk.p04_guardrails;

import java.util.ArrayList;
import java.util.List;

/**
 * Handing a case to a person.
 * <p>
 * WHEN to escalate is mostly the model's judgement, guided by rules and few-shot examples in the
 * system prompt (see prompts/v1/payout-desk-system.st). Code forces it only where a rule is hard:
 * the tool guard escalates every payout over the limit, whatever the model thinks.
 * <p>
 * HOW to escalate is code: a ticket with a {@link HandoffSummary} that stands on its own, because
 * the adjuster cannot see the chat. Code rejects a summary with missing fields.
 */
public class Escalation {

    /** What the agent does with a customer message. Used to compare escalation signals in stage 4. */
    public enum Action {
        ESCALATE, HANDLE, ASK_FOR_IDENTIFIER
    }

    /**
     * Everything an adjuster needs to act without reading the conversation.
     *
     * @param amounts             the money involved, with currency, e.g. "claimed GBP 7,750.00; payable GBP 7,500.00"
     * @param actionsTaken        what was already done, so nobody repeats it or contradicts it
     * @param recommendedNextStep one concrete action, not "please review"
     */
    public record HandoffSummary(String policyholderId, String claimId, String issue, String rootCause,
            String amounts, List<String> actionsTaken, String recommendedNextStep) {

        /** The fields that are blank. An adjuster cannot ask the chat what was meant. */
        public List<String> missingFields() {
            List<String> missing = new ArrayList<>();
            if (blank(policyholderId)) missing.add("policyholderId");
            if (blank(claimId)) missing.add("claimId");
            if (blank(issue)) missing.add("issue");
            if (blank(rootCause)) missing.add("rootCause");
            if (blank(amounts)) missing.add("amounts");
            if (actionsTaken == null || actionsTaken.isEmpty()) missing.add("actionsTaken");
            if (blank(recommendedNextStep)) missing.add("recommendedNextStep");
            return missing;
        }

        public String render() {
            StringBuilder text = new StringBuilder()
                    .append("HANDOFF ").append(claimId).append(" (policyholder ").append(policyholderId).append(")\n")
                    .append("  Issue      : ").append(issue).append('\n')
                    .append("  Root cause : ").append(rootCause).append('\n')
                    .append("  Amounts    : ").append(amounts).append('\n')
                    .append("  Done so far:\n");
            actionsTaken.forEach(a -> text.append("    - ").append(a).append('\n'));
            return text.append("  Next step  : ").append(recommendedNextStep).toString();
        }

        private static boolean blank(String value) {
            return value == null || value.isBlank();
        }
    }

    /** A case in the adjusters' queue. {@code reasonCode} lets the team count why cases arrive. */
    public record Ticket(String ticketId, String reasonCode, String openedBy, HandoffSummary summary) {
    }

    private final AuditLog audit;
    private final List<Ticket> queue = new ArrayList<>();

    public Escalation(AuditLog audit) {
        this.audit = audit;
    }

    /** Opens a ticket. Throws if the summary is incomplete: callers turn that into a VALIDATION result. */
    public Ticket open(String reasonCode, HandoffSummary summary, String openedBy) {
        List<String> missing = summary.missingFields();
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("Handoff summary is missing " + missing
                    + ". The adjuster cannot see the chat, so every field is required.");
        }
        Ticket ticket = new Ticket("ESC-" + String.format("%04d", queue.size() + 1), reasonCode, openedBy, summary);
        queue.add(ticket);
        audit.record(openedBy, "escalate " + summary.claimId() + " as " + ticket.ticketId(), AuditLog.Outcome.ESCALATED,
                reasonCode + ": " + summary.issue());
        return ticket;
    }

    public List<Ticket> queue() {
        return List.copyOf(queue);
    }

    // ------------------------------------------------------------------ poor signals, for comparison (stage 4)

    /**
     * ANTI-PATTERN: escalate when sentiment is very negative. Anger is not the same as needing a
     * person: an angry customer with a fixable problem wants the fix, and a calm customer who asks
     * for a human must get one.
     */
    public static Action bySentiment(double sentiment) {
        return sentiment <= -0.6 ? Action.ESCALATE : Action.HANDLE;
    }

    /**
     * ANTI-PATTERN: escalate when the model's self-reported confidence is low. Models are often
     * confidently wrong and unsure about easy cases; the number is not calibrated (P9 measures this).
     */
    public static Action byConfidence(double modelConfidence) {
        return modelConfidence < 0.7 ? Action.ESCALATE : Action.HANDLE;
    }
}
