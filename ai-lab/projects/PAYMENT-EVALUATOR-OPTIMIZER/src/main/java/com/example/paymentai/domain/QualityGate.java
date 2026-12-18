package com.example.paymentai.domain;

import com.example.paymentai.domain.Models.*;

/** Code-owned routing policy. Judge recommendation cannot override blocking gates or limits. */
public final class QualityGate {
    public Action decide(Check validation, JudgeReport judge, boolean canRevise, boolean canFetch) {
        if (validation.uncorrectable()) return Action.HUMAN_REVIEW;
        if (validation.blocking()) return canRevise ? Action.REVISE : Action.HUMAN_REVIEW;
        if (judge == null) return Action.HUMAN_REVIEW;
        if (judge.issues() == null || judge.recommendedAction() == null) return Action.HUMAN_REVIEW;
        for(double score : new double[]{judge.relevance(),judge.faithfulness(),judge.completeness(),judge.clarity()})
            if (!Double.isFinite(score) || score < 0 || score > 1) return Action.HUMAN_REVIEW;
        if (judge.issues().stream().anyMatch(i -> i.blocking() && !i.correctable())) return Action.HUMAN_REVIEW;
        if (judge.recommendedAction() == Action.FETCH_MORE) return canFetch ? Action.FETCH_MORE : Action.HUMAN_REVIEW;
        if (judge.recommendedAction() == Action.ABSTAIN) return Action.ABSTAIN;
        if (judge.recommendedAction() == Action.HUMAN_REVIEW || judge.recommendedAction() == Action.SYSTEM_FAILURE) return Action.HUMAN_REVIEW;
        // Hard score thresholds are project starter policy, not calibrated probability estimates.
        if (judge.faithfulness() < 0.90 || judge.relevance() < 0.75 || judge.completeness() < 0.80 ||
                judge.issues().stream().anyMatch(Issue::blocking))
            return canRevise ? Action.REVISE : Action.HUMAN_REVIEW;
        return judge.recommendedAction() == Action.ACCEPT ? Action.ACCEPT : (canRevise ? Action.REVISE : Action.HUMAN_REVIEW);
    }
}
