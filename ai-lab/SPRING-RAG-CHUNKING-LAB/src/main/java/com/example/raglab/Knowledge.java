package com.example.raglab;
import java.util.List;

/** Plain data records: inspect these before looking at model APIs. */
public final class Knowledge {
    private Knowledge() {}
    public record SourceDocument(String id, String title, String version, String source, String text) {}
    public record ParentChunk(String id, String documentId, String version, String source,
            List<String> headingPath, String text, int startLine, int endLine) {
        public String searchText() { return String.join(" / ", headingPath) + "\n\n" + text; }
    }
    public record ChildChunk(String id, String parentId, String documentId, String version, String source,
            List<String> headingPath, List<String> contentTypes, String text, int startLine, int endLine) {
        public String searchText() { return String.join(" / ", headingPath) + "\n\n" + text; }
    }
    public record ParsedDocument(SourceDocument document, List<ParentChunk> parents, List<ChildChunk> children) {}
    public record SearchHit(ChildChunk child, double score) {}
    public enum RetrievalMode { STRUCTURAL, PARENT_CHILD }
    public record Evidence(String citationId, String unitId, String documentId, String version, String source,
            List<String> headingPath, String text, int startLine, int endLine) {}
    public record RetrievalResult(String query, RetrievalMode mode, String searchMethod,
            List<SearchHit> childHits, List<Evidence> evidence, List<String> omittedUnitIds,
            int contextCharacters, String context, List<String> trace) {}
    public record Comparison(RetrievalResult structural, RetrievalResult parentChild) {}
    public record Answer(String answer, boolean citationIdsValid, List<String> warnings, RetrievalResult retrieval) {}
}
