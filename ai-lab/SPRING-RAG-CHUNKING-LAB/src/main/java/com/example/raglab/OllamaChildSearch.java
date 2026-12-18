package com.example.raglab;
import com.example.raglab.Knowledge.*;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.*;
import org.springframework.ai.ollama.api.OllamaEmbeddingOptions;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.Map;

/** Lesson 2: real Spring AI embeddings and cosine search for a small learning corpus. */
@Component
@Profile("ollama")
public class OllamaChildSearch implements ChildSearch {
    private final SimpleVectorStore store;
    private final Catalog catalog;
    private final double minScore;
    private final String queryPrefix;
    public OllamaChildSearch(Catalog catalog, EmbeddingModel model, LabProperties limits,
            @Value("${spring.ai.ollama.embedding.model}") String embeddingModelName,
            @Value("${lab.embedding-document-prefix:}") String documentPrefix,
            @Value("${lab.embedding-query-prefix:}") String queryPrefix) {
        this.catalog = catalog;
        this.minScore = limits.vectorMinScore();
        this.queryPrefix = queryPrefix;
        this.store = SimpleVectorStore.builder(withExplicitOptions(model, embeddingModelName)).build();
        // Only children are embedded. Parent source text stays in Catalog.
        store.add(catalog.children().stream().map(c -> Document.builder().id(c.id())
                .text(documentPrefix + c.searchText()).metadata(Map.of("parentId",c.parentId(),
                        "documentId",c.documentId(),"version",c.version(),"source",c.source())).build()).toList());
    }
    @Override public List<SearchHit> search(String query, int topK) {
        List<Document> found = store.similaritySearch(SearchRequest.builder().query(queryPrefix+query)
                .topK(topK).similarityThreshold(minScore).build());
        return found.stream().map(d -> new SearchHit(catalog.child(d.getId()),d.getScore()==null?0:d.getScore())).toList();
    }
    @Override public String method() { return "OLLAMA_EMBEDDING_COSINE"; }
    private static EmbeddingModel withExplicitOptions(EmbeddingModel delegate, String modelName) {
        // In Spring AI 2.0.2 generic embedding options can omit Ollama-specific defaults.
        // Typed options explicitly pin the configured model and forbid silent truncation.
        // The HTTP contract test checks the actual outgoing requests.
        return new AbstractEmbeddingModel() {
            @Override public EmbeddingResponse call(EmbeddingRequest request) {
                return delegate.call(new EmbeddingRequest(request.getInstructions(),
                        OllamaEmbeddingOptions.builder().model(modelName).truncate(false).build()));
            }
            @Override public float[] embed(Document document) { return embed(document.getText()); }
        };
    }
}
