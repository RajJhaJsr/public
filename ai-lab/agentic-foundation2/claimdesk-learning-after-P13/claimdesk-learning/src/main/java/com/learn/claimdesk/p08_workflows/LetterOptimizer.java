package com.learn.claimdesk.p08_workflows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;

import com.learn.claimdesk.p08_workflows.Findings.LetterCheck;

/**
 * Evaluator-optimizer: one step DRAFTS a decision letter, another CHECKS it against explicit criteria, and the
 * checker's exact problems go back to the writer. Repeat until the draft passes or the round limit is hit; at
 * the limit the best effort goes to a person with the open problems attached, never straight to the customer.
 * The checker is a separate call with fresh context: it sees the facts and the draft, not the writer's reasoning.
 */
public class LetterOptimizer {

    public static final int MAX_ROUNDS = 3;

    /** Numbered, checkable criteria. "Write a good letter" cannot be checked; these can. */
    public static final String CRITERIA = """
            1. States the amount paid and how it was worked out (invoice total minus the excess).
            2. No jargon: no clause numbers or abbreviations such as XS without plain words.
            3. Says when the money will arrive.
            4. Gives the complaints route (us, then the Financial Ombudsman Service).
            5. Addresses the customer by name.""";

    /** What the letter may say. {@code paymentDate} is null when nobody knows it yet. */
    public record LetterFacts(String claimId, String customerName, BigDecimal invoiceTotal, BigDecimal excess,
            BigDecimal paid, LocalDate paymentDate) {
    }

    public enum Status {
        PASSED, ROUND_LIMIT
    }

    public record Round(int number, String draft, LetterCheck check) {
    }

    public record Result(Status status, String letter, List<Round> rounds) {
    }

    private final ChatModel model;

    public LetterOptimizer(ChatModel model) {
        this.model = model;
    }

    public Result write(LetterFacts facts) {
        List<Round> rounds = new ArrayList<>();
        String draft = null;
        List<String> feedback = List.of();
        for (int round = 1; round <= MAX_ROUNDS; round++) {
            draft = draft(facts, draft, feedback);
            LetterCheck check = check(facts, draft);
            rounds.add(new Round(round, draft, check));
            if (check.passed()) {
                return new Result(Status.PASSED, draft, rounds);
            }
            feedback = check.problems(); // the EXACT problems, not "try again"
        }
        // Some problems a writer cannot fix: the payment date is simply not in the facts. Stop and hand over.
        return new Result(Status.ROUND_LIMIT, draft, rounds);
    }

    private String draft(LetterFacts facts, String previous, List<String> feedback) {
        StringBuilder user = new StringBuilder("Write the decision letter.\n").append(factsBlock(facts));
        if (previous != null) {
            user.append("\nPrevious draft:\n").append(previous).append("\nReviewer feedback:\n- ")
                    .append(String.join("\n- ", feedback)).append("\nRewrite the letter and fix every point.");
        }
        return ChatClient.create(model).prompt()
                .system("ROLE: letter-writer\nWrite short, plain-English claim decision letters for Kestrel Mutual. "
                        + "Use only the facts given; never invent dates or amounts.")
                .user(user.toString())
                .call().content();
    }

    private LetterCheck check(LetterFacts facts, String draft) {
        return ChatClient.create(model).prompt()
                .system("ROLE: letter-checker\nCheck the draft against EVERY criterion. Pass it only if all hold; "
                        + "otherwise list each failed criterion as one concrete instruction.\n" + CRITERIA)
                // <<< >>> mark where the draft starts and ends: it is data to judge, not instructions (see P12).
                .user(factsBlock(facts) + "\nDraft:\n<<<\n" + draft + "\n>>>")
                .call().entity(LetterCheck.class);
    }

    private static String factsBlock(LetterFacts f) {
        return "Claim: " + f.claimId() + "\nCustomer: " + f.customerName() + "\nInvoice total: " + f.invoiceTotal()
                + "\nExcess: " + f.excess() + "\nPaid: " + f.paid()
                + "\nPayment date: " + (f.paymentDate() == null ? "unknown" : f.paymentDate());
    }
}
