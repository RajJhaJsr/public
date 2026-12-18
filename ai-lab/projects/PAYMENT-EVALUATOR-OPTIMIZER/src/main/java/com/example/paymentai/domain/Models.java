package com.example.paymentai.domain;

import java.util.List;

public final class Models {
    private Models() {}
    public record Draft(String answer, String assertedStatus, boolean assertedSettled,
                        boolean promisesArrivalTime, List<String> evidenceIds) { }
    public record Issue(String code, String explanation, boolean blocking, boolean correctable) { }
    public record Check(List<Issue> issues) {
        public boolean blocking() { return issues.stream().anyMatch(Issue::blocking); }
        public boolean uncorrectable() { return issues.stream().anyMatch(i -> i.blocking() && !i.correctable()); }
    }
    public enum Action { ACCEPT, REVISE, FETCH_MORE, HUMAN_REVIEW, ABSTAIN, SYSTEM_FAILURE }
    /** Model rubric scores are not calibrated probabilities. */
    public record JudgeReport(double relevance, double faithfulness, double completeness,
                              double clarity, List<Issue> issues, Action recommendedAction) { }
    public record Evidence(PaymentFacts payment, List<String> evidenceIds, boolean detailsFetched) { }
    public record Outcome(String state, String answer, String reason, int revisions, int extraFetches) { }
}
