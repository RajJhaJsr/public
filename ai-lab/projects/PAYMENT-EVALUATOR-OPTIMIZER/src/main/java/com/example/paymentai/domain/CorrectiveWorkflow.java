package com.example.paymentai.domain;

import com.example.paymentai.domain.Models.*;
import com.example.paymentai.domain.Ports.*;
import java.time.*;
import java.util.*;

/** Bounded synchronous engine: corrections to CURRENT answer, not global prompt updates. */
public final class CorrectiveWorkflow {
    private final EvidenceProvider provider;
    private final Generator generator;
    private final Judge judge;
    private final Optimizer optimizer;
    private final PaymentAnswerValidator validator;
    private final QualityGate gate;
    private final Events events;
    private final int maxRevisions, maxFetches;
    private final Duration deadline;

    public CorrectiveWorkflow(EvidenceProvider provider, Generator generator, Judge judge, Optimizer optimizer,
                              PaymentAnswerValidator validator, QualityGate gate, Events events,
                              int maxRevisions, int maxFetches, Duration deadline) {
        this.provider = provider; this.generator = generator; this.judge = judge; this.optimizer = optimizer;
        this.validator = validator; this.gate = gate; this.events = events;
        this.maxRevisions = maxRevisions; this.maxFetches = maxFetches; this.deadline = deadline;
    }
    public Outcome execute(String executionId, String paymentId, String principalId, String question) {
        Instant until = Instant.now().plus(deadline);
        Evidence evidence = provider.initial(paymentId, principalId);  // enforce ACL before LLM
        events.append(executionId, "REQUEST", 0, "STARTED", Map.of("paymentId",paymentId,"principalId",principalId,"question",question));
        events.append(executionId, "FACT_FETCH", 0, "OK", evidence);
        int revisions = 0, extraFetches = 0, grades = 0;
        Draft draft = generator.generate(question, evidence);
        events.append(executionId, "GENERATOR", 0, "DRAFT", draft);
        while (true) {
            if (Instant.now().isAfter(until))
                return new Outcome("HUMAN_REVIEW", null, "Deadline exhausted", revisions, extraFetches);
            Check check = validator.check(evidence, draft);
            events.append(executionId, "VALIDATOR", revisions, check.blocking() ? "FAIL" : "PASS", check);
            JudgeReport grade = null;
            if (!check.blocking()) {
                try {
                    grade = judge.evaluate(question, evidence, draft);
                    events.append(executionId, "JUDGE", ++grades, "EVALUATED", grade);
                } catch (RuntimeException e) {
                    events.append(executionId, "JUDGE", grades, "UNAVAILABLE", e.getClass().getSimpleName());
                    return new Outcome("HUMAN_REVIEW", null, "Judge unavailable; fail-closed", revisions, extraFetches);
                }
            }
            boolean canRevise = revisions < maxRevisions && Instant.now().isBefore(until);
            boolean canFetch = extraFetches < maxFetches && !evidence.detailsFetched() && Instant.now().isBefore(until);
            Action action = gate.decide(check, grade, canRevise, canFetch);
            events.append(executionId, "QUALITY_GATE", revisions, action.name(), Map.of("revisions", revisions, "fetches", extraFetches));
            switch (action) {
                case ACCEPT -> { return new Outcome("ACCEPTED", draft.answer(), "Validated by quality gate", revisions, extraFetches); }
                case FETCH_MORE -> {
                    evidence = provider.fetchDetails(evidence, principalId);
                    extraFetches++;
                    events.append(executionId, "FACT_FETCH", extraFetches, "EXPANDED", evidence);
                    draft = generator.generate(question, evidence);
                    events.append(executionId, "GENERATOR", revisions, "REGENERATED", draft);
                }
                case REVISE -> {
                    Draft next = optimizer.revise(question, evidence, draft, check, grade);
                    revisions++;
                    events.append(executionId, "OPTIMIZER", revisions, "REVISED", next);
                    draft = next; // never publish until revalidated
                }
                case ABSTAIN -> { return new Outcome("ABSTAINED", null, "Insufficient reliable information", revisions, extraFetches); }
                default -> { return new Outcome("HUMAN_REVIEW", null, "Quality gate: " + action, revisions, extraFetches); }
            }
        }
    }
}
