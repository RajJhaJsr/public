package com.learn.claimdesk.p04_guardrails;

import java.math.BigDecimal;

import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;

/**
 * The money rules, in plain Java. Not in the prompt: a prompt rule is followed most of the time,
 * and "most of the time" is not good enough for payouts.
 * <pre>
 *   amount            route            who decides
 *   up to 1,000       AUTO             the agent may pay (after the prerequisites)
 *   1,000 - 5,000     NEEDS_APPROVAL   an adjuster approves; the run pauses until then
 *   over 5,000        ESCALATE         blocked; the case goes to an adjuster with a handoff summary
 * </pre>
 * The limits are constants a compliance team can read and a test can pin down. Changing them is
 * a code review, not a prompt tweak that nobody notices.
 */
public class PayoutPolicy {

    public static final BigDecimal AUTO_LIMIT = new BigDecimal("1000.00");
    public static final BigDecimal APPROVAL_LIMIT = new BigDecimal("5000.00");

    /** The tool every rule here is about. */
    public static final String PAYOUT_TOOL = "approve_payout";

    public enum Route {
        AUTO, NEEDS_APPROVAL, ESCALATE
    }

    public record Decision(Route route, String reason) {
    }

    public Decision decide(BigDecimal amount) {
        if (amount.compareTo(AUTO_LIMIT) <= 0) {
            return new Decision(Route.AUTO, "amount " + amount + " is within the auto-pay limit of " + AUTO_LIMIT);
        }
        if (amount.compareTo(APPROVAL_LIMIT) <= 0) {
            return new Decision(Route.NEEDS_APPROVAL, "amount " + amount + " is over " + AUTO_LIMIT
                    + ": an adjuster must approve it");
        }
        return new Decision(Route.ESCALATE, "amount " + amount + " is over the agent limit of " + APPROVAL_LIMIT
                + ": only an adjuster may handle it");
    }

    /**
     * The bridge to Spring AI 2.1's human-in-the-loop support. ToolCallingManager asks this policy
     * about every tool call BEFORE running the batch; a "yes" makes it throw
     * ToolCallConfirmationRequiredException and nothing runs until a person decides.
     * <p>
     * It looks at the ARGUMENTS, not just the tool name: approve_payout for 820 runs straight away,
     * approve_payout for 3,400 waits for an adjuster. ({@code @Tool(requiresConfirmation = true)}
     * would pause every call of the tool, whatever the amount.)
     */
    public ToolCallConfirmationPolicy confirmationPolicy() {
        return (toolCall, toolMetadata) -> toolCall.name().equals(PAYOUT_TOOL)
                && decide(ToolGuard.amountArg(toolCall.arguments())).route() == Route.NEEDS_APPROVAL;
    }
}
