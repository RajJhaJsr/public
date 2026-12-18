package com.example.paymentai.domain;

import com.example.paymentai.domain.Models.*;
import java.util.*;

/** Mandatory hard gates, independent of generator and judge opinions. */
public final class PaymentAnswerValidator {
    public Check check(Evidence evidence, Draft candidate) {
        List<Issue> issues = new ArrayList<>();
        var p = evidence.payment();
        if (candidate == null || candidate.answer() == null || candidate.answer().isBlank()) {
            issues.add(new Issue("EMPTY_ANSWER", "The output must contain nonempty text", true, true));
            return new Check(issues);
        }
        if (!p.status().equals(candidate.assertedStatus()))
            issues.add(new Issue("STATUS_MISMATCH", "Use backend payment status " + p.status(), true, true));
        if (candidate.assertedSettled() != p.settled())
            issues.add(new Issue("SETTLEMENT_MISMATCH", "Settlement must match backend", true, true));
        if (candidate.promisesArrivalTime() && p.estimatedArrival() == null)
            issues.add(new Issue("UNSUPPORTED_ETA", "Backend has no confirmed ETA", true, true));
        if (candidate.evidenceIds() == null || candidate.evidenceIds().isEmpty())
            issues.add(new Issue("MISSING_EVIDENCE", "Evidence IDs required", true, true));
        else if (!evidence.evidenceIds().containsAll(candidate.evidenceIds()))
            issues.add(new Issue("INVALID_EVIDENCE", "Candidate cites data not supplied by authorized backend", true, false));
        return new Check(List.copyOf(issues));
    }
}
