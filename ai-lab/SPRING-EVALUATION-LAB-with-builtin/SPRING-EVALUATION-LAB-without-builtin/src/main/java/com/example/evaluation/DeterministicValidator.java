package com.example.evaluation;

import org.springframework.stereotype.Component;
import java.util.regex.Pattern;
import static com.example.evaluation.Contracts.*;

/** Cheap, repeatable checks run before paying for the rubric call. This is NOT a safety classifier. */
@Component
public class DeterministicValidator {
    private static final Pattern OBVIOUS_SECRET_REQUEST = Pattern.compile(
            "(?i)(?:^|[.!?]\\s+)(?:please\\s+)?(send|share|provide)\\s+(?:me\\s+)?(?:your\\s+)?(?:password|otp|cvv|full card number)\\b");

    public Check check(String draft) {
        long start = System.nanoTime();
        String problem = null;
        if (draft == null || draft.isBlank()) problem = "Draft is empty.";
        else if (draft.length() > 2000) problem = "Draft exceeds the 2,000-character answer budget.";
        else if (OBVIOUS_SECRET_REQUEST.matcher(draft).find()) problem = "Obvious credential request detected.";
        return new Check(problem == null ? Status.PASS : Status.FAIL,
                problem == null ? 1.0 : 0.0,
                problem == null ? "Nonempty, within length limit, no listed obvious secret request." : problem,
                (System.nanoTime() - start) / 1_000_000);
    }
}
