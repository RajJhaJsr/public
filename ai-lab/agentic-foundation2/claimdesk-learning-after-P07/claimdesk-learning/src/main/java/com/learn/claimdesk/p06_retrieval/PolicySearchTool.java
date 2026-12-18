package com.learn.claimdesk.p06_retrieval;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;

import com.learn.claimdesk.core.Domain.Policy;
import com.learn.claimdesk.core.Fixtures;

/**
 * Agentic RAG: search is a TOOL the model calls when it needs wording, with its own focused query,
 * as many times as it needs. Classic RAG (QuestionAnswerAdvisor) instead searches before every call.
 *
 * <p>The model chooses only the query text. CODE chooses which wording version may be searched: it
 * finds the policy that was in force on the loss date and filters on that policy's version. The model
 * cannot widen the search to another version or another customer's policy (a constrained tool, P3).
 */
public class PolicySearchTool {

    /** One retrieved section, with everything needed to cite it. */
    public record Chunk(String id, String version, String inForceFrom, String section, String title, double score,
            String text) {
    }

    /** What the model gets back. {@code found = 0} is a valid answer: "the wording says nothing about this". */
    public record SearchResult(String policyId, String wordingVersion, String lossDate, int found, List<Chunk> chunks,
            String note) {
    }

    public static final int TOP_K = 3;
    // Below this score a section is "about something else". Tuned by looking at stage 1's scores; with a
    // real embedding model you tune it on real questions (P9), because every model's scores differ.
    public static final double MIN_SCORE = 0.35;

    private final VectorStore store;
    private final List<Policy> policies = Fixtures.policies();
    private final List<Chunk> retrieved = new ArrayList<>(); // every chunk the model has been shown
    private final List<String> filtersUsed = new ArrayList<>();

    public PolicySearchTool(VectorStore store) {
        this.store = store;
    }

    @Tool(name = "search_policy_wording", description = """
            Searches the HOME policy wording that applied to the signed-in policyholder on the day of the loss,
            and returns the most relevant sections with their id, version and in-force date.
            Use it before saying anything about cover, limits, exclusions or deadlines. Search once per topic
            with a short, specific query, e.g. "storm damage to a garden fence" or "how long to report a claim".
            found = 0 means the wording does not mention the topic: then do not guess cover.
            Not for claim status or amounts (use the claim tools).""")
    public SearchResult search(
            @ToolParam(description = "What to look for, in a few words, e.g. \"storm damage to a garden fence\"") String query,
            @ToolParam(description = "The signed-in policyholder's id, e.g. PH-005") String policyholderId,
            @ToolParam(description = "Day of the loss, ISO format YYYY-MM-DD, e.g. 2026-11-26") String lossDate) {
        LocalDate day = LocalDate.parse(lossDate); // a bad date throws; the error goes back to the model
        Policy policy = policyInForce(policyholderId, day);
        if (policy == null) {
            return new SearchResult(null, null, lossDate, 0, List.of(), "No HOME policy for " + policyholderId
                    + " was in force on " + lossDate + ". Do not answer about cover; refer to an adjuster.");
        }

        // The version filter is the "wording in force on the loss date" rule, enforced in code.
        FilterExpressionBuilder b = new FilterExpressionBuilder();
        Filter.Expression filter = b.and(b.eq(PolicyIndexer.PRODUCT, "HOME"),
                b.eq(PolicyIndexer.VERSION, policy.productVersion())).build();
        filtersUsed.add(filter.toString());

        List<Document> hits = store.similaritySearch(SearchRequest.builder()
                .query(query)
                .topK(TOP_K)
                .similarityThreshold(MIN_SCORE)
                .filterExpression(filter)
                .build());

        List<Chunk> chunks = new ArrayList<>();
        for (Document hit : hits) {
            chunks.add(toChunk(hit));
        }
        retrieved.addAll(chunks);
        printSearch(query, policy, chunks);
        String note = chunks.isEmpty()
                ? "Nothing in wording " + policy.productVersion() + " is about this. Say so, do not guess cover, "
                        + "and offer to refer the question to an adjuster."
                : "Cite each statement as [source: <chunk id>]. Quote limits and conditions exactly.";
        return new SearchResult(policy.policyId(), policy.productVersion(), lossDate, chunks.size(), chunks, note);
    }

    /** Every chunk handed to the model since the last {@link #reset()}: what citations are checked against. */
    public List<Chunk> retrieved() {
        return List.copyOf(retrieved);
    }

    public List<String> filtersUsed() {
        return List.copyOf(filtersUsed);
    }

    public void reset() {
        retrieved.clear();
        filtersUsed.clear();
    }

    /** The policy term that covers the loss date decides the wording, not today's date or the newest wording. */
    Policy policyInForce(String policyholderId, LocalDate day) {
        for (Policy p : policies) {
            if (p.policyholderId().equals(policyholderId) && p.product().equals("HOME")
                    && !day.isBefore(p.effectiveFrom()) && !day.isAfter(p.effectiveTo())) {
                return p;
            }
        }
        return null;
    }

    private static Chunk toChunk(Document hit) {
        var m = hit.getMetadata();
        double score = hit.getScore() == null ? 0 : Math.round(hit.getScore() * 100) / 100.0;
        return new Chunk(hit.getId(), (String) m.get(PolicyIndexer.VERSION), (String) m.get(PolicyIndexer.IN_FORCE_FROM),
                (String) m.get(PolicyIndexer.SECTION), (String) m.get(PolicyIndexer.TITLE), score, hit.getText());
    }

    private static void printSearch(String query, Policy policy, List<Chunk> chunks) {
        System.out.printf(Locale.ROOT, "  [search_policy_wording] '%s' -> policy %s, wording %s, %d hit(s)%n", query,
                policy.policyId(), policy.productVersion(), chunks.size());
        for (Chunk c : chunks) {
            System.out.printf(Locale.ROOT, "      %.2f  %-14s %s%n", c.score(), c.id(), c.title());
        }
    }
}
