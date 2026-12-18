package com.learn.claimdesk.p08_workflows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.p08_workflows.Findings.Finding;

/**
 * Review precision lives in the criteria, not in adjectives. Three ways to instruct a reviewer:
 * <ul>
 * <li>{@link #VAGUE}: "flag anything that looks wrong" - every reviewer invents its own bar.</li>
 * <li>{@link #CONSERVATIVE}: the same plus "be conservative" - sounds stricter, defines nothing.</li>
 * <li>{@link #explicit}: named categories, a concrete example per severity level, and acceptable-vs-problem
 * examples (prompts/v1/qa-criteria-explicit.st).</li>
 * </ul>
 * Plus two code-side controls: switching off a noisy category, and routing low-confidence findings to people.
 */
public final class ReviewCriteria {

    public static final String VAGUE = "You are a QA reviewer. Review this closed claim decision and flag anything "
            + "that looks wrong.";
    public static final String CONSERVATIVE = VAGUE + " Be conservative: only report findings you are sure about.";

    /** The pattern tag of the subjective "tone" category: the one that stays noisy even with good criteria. */
    public static final String TONE = "letter-tone";

    private static final String TONE_RULE = "- tone: the letter's tone is cold or unhelpful (tag " + TONE + ").";

    /** Findings that go out in the report vs findings a person must look at first. */
    public record Split(List<Finding> report, List<Finding> humanReview) {
    }

    private ReviewCriteria() {
    }

    /**
     * The explicit criteria, with switched-off categories left OUT of the prompt. Removing a category from the
     * prompt (not only filtering its findings) also stops it from distracting the reviewer.
     */
    public static String explicit(Set<String> disabledTags) {
        return PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/v1/qa-criteria-explicit.st"))
                .variables(Map.of("insurer", "Kestrel Mutual", "toneRule", disabledTags.contains(TONE) ? "" : TONE_RULE))
                .build().render();
    }

    /**
     * Drops findings from switched-off categories. Belt and braces: the category is also out of the prompt, but
     * a model may still report it, and a noisy category teaches people to ignore the accurate ones.
     */
    public static List<Finding> withoutDisabled(List<Finding> findings, Set<String> disabledTags) {
        return findings.stream().filter(f -> !disabledTags.contains(f.patternTag())).toList();
    }

    /** Below the threshold a finding goes to a person, not straight into the report. */
    public static Split routeByConfidence(List<Finding> findings, double threshold) {
        List<Finding> report = new ArrayList<>();
        List<Finding> human = new ArrayList<>();
        for (Finding finding : findings) {
            (finding.confidence() >= threshold ? report : human).add(finding);
        }
        return new Split(report, human);
    }

    /**
     * Precision = real problems reported / everything reported. {@code realProblems} holds "claimId pattern-tag"
     * keys from a labelled review (in P9 this becomes a golden dataset).
     */
    public static double precision(List<Finding> findings, Set<String> realProblems) {
        if (findings.isEmpty()) {
            return 1.0;
        }
        long real = findings.stream().filter(f -> realProblems.contains(f.claimId() + " " + f.patternTag())).count();
        return (double) real / findings.size();
    }
}
