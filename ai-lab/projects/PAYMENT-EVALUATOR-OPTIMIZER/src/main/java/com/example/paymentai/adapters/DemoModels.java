package com.example.paymentai.adapters;

import com.example.paymentai.domain.Models.*;
import com.example.paymentai.domain.Ports.*;
import java.util.*;

/** Reproducible fixtures to learn and test the workflow without running a model. */
public final class DemoModels {
    private DemoModels() {}
    public static class GeneratorImpl implements Generator {
        @Override public Draft generate(String question, Evidence evidence) {
            var p = evidence.payment();
            if (p.id().equals("PAY-1001")) return new Draft(
                "Your transfer is complete and will arrive within 24 hours.", "SETTLED", true, true, evidence.evidenceIds());
            return canonical(evidence);
        }
    }
    private static Draft canonical(Evidence evidence) {
        var p = evidence.payment();
        String text = p.settled() ?
            "Your transfer has settled according to the payment-status service." :
            "Your transfer is pending review and has not settled. There is no confirmed arrival time." +
                (p.reviewReason() == null ? "" : " Review information: " + p.reviewReason() + ".");
        return new Draft(text, p.status(), p.settled(), false, evidence.evidenceIds());
    }
    public static class JudgeImpl implements Judge {
        @Override public JudgeReport evaluate(String question, Evidence evidence, Draft draft) {
            var p = evidence.payment();
            if (p.reviewReason() != null && p.reviewReason().startsWith("CONFLICT:"))
                return new JudgeReport(.90, .50, .40, .90, List.of(new Issue("SOURCE_CONFLICT", "Upstream payment processors disagree", true, false)), Action.HUMAN_REVIEW);
            if (!p.settled() && p.reviewReason() == null)
                return new JudgeReport(.90, 1.0, .65, .90, List.of(new Issue("REVIEW_CAUSE_MISSING", "Fetch exception details", true, true)), Action.FETCH_MORE);
            return new JudgeReport(.97, .99, .98, .93, List.of(), Action.ACCEPT);
        }
    }
    public static class OptimizerImpl implements Optimizer {
        @Override public Draft revise(String question, Evidence evidence, Draft before, Check check, JudgeReport grade) {
            return canonical(evidence);
        }
    }
}
