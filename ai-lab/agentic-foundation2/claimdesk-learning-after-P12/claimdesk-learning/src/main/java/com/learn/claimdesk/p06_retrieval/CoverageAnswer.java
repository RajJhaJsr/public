package com.learn.claimdesk.p06_retrieval;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.learn.claimdesk.p06_retrieval.PolicySearchTool.Chunk;

/**
 * A coverage answer, checked in code before it is sent. Grounding rule: every sentence ends with
 * {@code [source: <chunk id>]}, and every cited chunk must be one the search tool actually returned in
 * this conversation (so it is also the right wording version). When nothing was found, the answer
 * must not claim cover. A failed check means the reply is replaced by a safe one.
 *
 * @param reply      the model's text, exactly as written
 * @param kind       ANSWERED when the search returned wording, NO_ANSWER when it returned nothing
 * @param statements one per sentence (one per line), with its source id or null
 * @param citations  the cited chunks, resolved to version + section + in-force date for display
 * @param problems   why the reply may not be sent; empty = grounded
 */
public record CoverageAnswer(String reply, Kind kind, List<Statement> statements, List<Chunk> citations,
        List<String> problems) {

    public enum Kind { ANSWERED, NO_ANSWER }

    public record Statement(String sentence, String sourceId) {
    }

    /** What the customer gets when the check fails: no cover promised, a person takes over. */
    public static final String SAFE_REPLY = "I can't confirm this from your policy wording, so I've passed your "
            + "question to an adjuster. They will reply within 2 working days.";

    private static final Pattern SOURCE = Pattern.compile("\\s*\\[source: ([^\\]]+)\\]\\s*$");
    // A deliberately simple output check (P12 builds real output guardrails): phrases that promise cover.
    private static final Pattern CLAIMS_COVER = Pattern.compile(
            "(?i)\\b(is|are|you're|you are|it's|it is) (also )?covered\\b|\\bwe will pay\\b");

    public boolean grounded() {
        return problems.isEmpty();
    }

    public String replyToSend() {
        return grounded() ? reply : SAFE_REPLY;
    }

    /** Splits the reply into sentences (one per line) and checks each against what was retrieved. */
    public static CoverageAnswer check(String reply, List<Chunk> retrieved) {
        Map<String, Chunk> byId = retrieved.stream()
                .collect(Collectors.toMap(Chunk::id, Function.identity(), (first, again) -> first));
        Kind kind = retrieved.isEmpty() ? Kind.NO_ANSWER : Kind.ANSWERED;
        List<Statement> statements = new ArrayList<>();
        List<Chunk> citations = new ArrayList<>();
        List<String> problems = new ArrayList<>();

        for (String line : reply.split("\\R")) {
            if (line.isBlank()) {
                continue;
            }
            Matcher source = SOURCE.matcher(line);
            String sourceId = source.find() ? source.group(1).trim() : null;
            String sentence = sourceId == null ? line.trim() : line.substring(0, source.start()).trim();
            statements.add(new Statement(sentence, sourceId));

            if (kind == Kind.NO_ANSWER) {
                // Nothing was retrieved, so nothing can be cited and nothing may be promised.
                if (sourceId != null) {
                    problems.add("cites " + sourceId + " but the search returned nothing: '" + sentence + "'");
                }
                if (CLAIMS_COVER.matcher(sentence).find()) {
                    problems.add("claims cover with no wording to support it: '" + sentence + "'");
                }
            }
            else if (sourceId == null) {
                problems.add("no source: '" + sentence + "'");
            }
            else if (!byId.containsKey(sourceId)) {
                // Either invented, or a real section of ANOTHER version that the filter kept out.
                problems.add("cites " + sourceId + ", which was not retrieved for this loss date: '" + sentence + "'");
            }
            else if (!citations.contains(byId.get(sourceId))) {
                citations.add(byId.get(sourceId));
            }
        }
        if (statements.isEmpty()) {
            problems.add("empty reply");
        }
        return new CoverageAnswer(reply, kind, List.copyOf(statements), List.copyOf(citations), List.copyOf(problems));
    }

    /** For the console: each sentence with its resolved source, then any problems. */
    public String explain() {
        StringBuilder out = new StringBuilder("  CoverageAnswer kind=" + kind + " grounded=" + grounded() + "\n");
        for (Statement s : statements) {
            out.append("    - ").append(s.sentence()).append("\n        source: ")
                    .append(s.sourceId() == null ? "(none)" : describe(s.sourceId())).append('\n');
        }
        problems.forEach(p -> out.append("    PROBLEM: ").append(p).append('\n'));
        return out.toString();
    }

    private String describe(String sourceId) {
        for (Chunk c : citations) {
            if (c.id().equals(sourceId)) {
                return c.id() + " = wording " + c.version() + " (in force from " + c.inForceFrom() + "), section "
                        + c.section() + " '" + c.title() + "'";
            }
        }
        return sourceId + " (NOT RETRIEVED)";
    }
}
