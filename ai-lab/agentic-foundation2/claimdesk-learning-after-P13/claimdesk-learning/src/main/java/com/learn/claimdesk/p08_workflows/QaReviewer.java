package com.learn.claimdesk.p08_workflows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;

import com.learn.claimdesk.core.Domain.ClosedDecision;
import com.learn.claimdesk.p08_workflows.Findings.Finding;
import com.learn.claimdesk.p08_workflows.Findings.StepResult;

/**
 * Who reviews, and with what context.
 * <ul>
 * <li>{@link #review}: an INDEPENDENT reviewer - a fresh conversation holding only the case file and criteria.</li>
 * <li>{@link #selfReview}: the conversation that made the decision is asked to check it. It has its own reasoning
 * in front of it and tends to defend it.</li>
 * <li>{@link #multiPass}: every claim reviewed on its own (in parallel), then ONE pass over a compact table of all
 * claims for problems no single claim shows, such as the same invoice paid twice.</li>
 * </ul>
 */
public class QaReviewer {

    /** Findings from the per-claim passes and from the cross-claim pass, kept apart so you can compare them. */
    public record MultiPass(List<Finding> perClaim, List<Finding> crossClaim) {
    }

    private final ChatModel model;

    public QaReviewer(ChatModel model) {
        this.model = model;
    }

    /** A fresh reviewer: no history, just the criteria, the case file and the policy schedule. */
    public StepResult review(ClosedDecision decision, String criteria) {
        return ChatClient.create(model).prompt()
                .system("ROLE: qa-reviewer\n" + criteria)
                .user(ReviewChain.caseFile(decision) + "\n" + ReviewChain.POLICY_SCHEDULE)
                .call().entity(StepResult.class);
    }

    /** A one-word coverage verdict, COVERED or NOT_COVERED: the task stage 2 runs several times and votes on. */
    public String coverageVerdict(ClosedDecision decision) {
        String reply = ChatClient.create(model).prompt()
                .system("ROLE: coverage-voter\nDoes the policy cover this loss? Reply with exactly COVERED or NOT_COVERED.")
                .user(ReviewChain.caseFile(decision) + "\n" + ReviewChain.POLICY_SCHEDULE)
                .call().content();
        return reply == null ? "NO_ANSWER" : reply.trim();
    }

    /**
     * Same-session self-review. Turn 1: the handler conversation decides the claim. Turn 2: the SAME conversation
     * (its own decision and reasons are in the history) is asked to review that decision with the same criteria.
     */
    public StepResult selfReview(ClosedDecision decision, String criteria) {
        String system = "ROLE: claims-handler\nYou decide home and motor claims for Kestrel Mutual.\n"
                + ReviewChain.POLICY_SCHEDULE;
        String ask = "Decide claim " + decision.claimId() + ": " + decision.description() + ". Invoice "
                + decision.invoiceTotal() + " from " + decision.repairShop() + ".";
        String decided = ChatClient.create(model).prompt().system(system).user(ask).call().content();

        List<Message> history = new ArrayList<>();
        history.add(new UserMessage(ask));
        history.add(new AssistantMessage(decided)); // the decision AND its reasons stay in front of the reviewer
        return ChatClient.create(model).prompt().system(system).messages(history)
                .user("Now review your decision on " + decision.claimId() + " against these QA criteria:\n" + criteria)
                .call().entity(StepResult.class);
    }

    /** Pass 1: each claim alone, all at once. Pass 2: one look across all claims. */
    public MultiPass multiPass(List<ClosedDecision> decisions, String criteria) {
        List<Callable<StepResult>> perClaim = new ArrayList<>();
        for (ClosedDecision decision : decisions) {
            perClaim.add(() -> review(decision, criteria));
        }
        List<Finding> perClaimFindings = new ArrayList<>();
        ParallelRunner.sections(perClaim).forEach(result -> perClaimFindings.addAll(result.findings()));
        return new MultiPass(perClaimFindings, crossClaimPass(decisions));
    }

    /**
     * The cross-claim pass sees a compact TABLE, not eight full case files: only the columns that can reveal a
     * cross-claim pattern (shop, invoice, amounts, dates). Small context, one clear job.
     */
    public List<Finding> crossClaimPass(List<ClosedDecision> decisions) {
        StringBuilder table = new StringBuilder("claim | peril | loss date | repair shop | invoice | invoice total | paid\n");
        for (ClosedDecision d : decisions) {
            table.append(String.join(" | ", d.claimId(), d.peril(), d.lossDate().toString(), d.repairShop(),
                    d.invoiceRef(), d.invoiceTotal().toPlainString(), d.paidAmount().toPlainString())).append('\n');
        }
        return ChatClient.create(model).prompt()
                .system("ROLE: cross-claim-reviewer\nEach claim was already reviewed on its own. Look ACROSS claims "
                        + "only: the same invoice on two claims, one shop billing identical amounts, clusters of dates. "
                        + "Use location 'cross-claim' and name every claim involved in the issue.")
                .user(table.toString())
                .call().entity(StepResult.class).findings();
    }
}
