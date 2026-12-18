package com.example.raglab;
import com.example.raglab.Knowledge.SearchHit;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import java.util.*;
import java.util.regex.Pattern;

/** Deterministic word-overlap demo: no model, embeddings, BM25, or semantic search. */
@Component
@Profile("!ollama")
public class KeywordChildSearch implements ChildSearch {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:-[\\p{L}\\p{N}]+)*");
    private static final Set<String> STOP = Set.of("a","an","the","and","or","is","are","to","of","in","on","for","what","how","can","i","we","it","with","this","that","do","does","be","my");
    private final Catalog catalog;
    public KeywordChildSearch(Catalog catalog) { this.catalog = catalog; }
    @Override public List<SearchHit> search(String query, int topK) {
        Set<String> wanted = words(query);
        if (wanted.isEmpty()) return List.of();
        return catalog.children().stream().map(c -> {
            Set<String> body = words(c.text());
            Set<String> title = words(c.headingPath().get(c.headingPath().size()-1));
            // Distinct query words plus a heading bonus. Score is not confidence.
            double score = wanted.stream().mapToDouble(w -> (body.contains(w)?1:0) + (title.contains(w)?1:0)).sum();
            return new SearchHit(c, score);
        }).filter(h -> h.score() > 0)
          .sorted(Comparator.comparingDouble(SearchHit::score).reversed().thenComparing(h -> h.child().id()))
          .limit(topK).toList();
    }
    @Override public String method() { return "KEYWORD_OVERLAP_DEMO"; }
    private static Set<String> words(String text) {
        Set<String> result = new HashSet<>();
        WORD.matcher(text.toLowerCase(Locale.ROOT)).results().map(m -> m.group()).filter(w -> !STOP.contains(w)).forEach(result::add);
        return result;
    }
}
