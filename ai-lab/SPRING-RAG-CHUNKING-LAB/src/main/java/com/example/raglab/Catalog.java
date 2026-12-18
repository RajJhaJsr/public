package com.example.raglab;
import com.example.raglab.Knowledge.*;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Immutable source/parent/child stores rebuilt at startup; no database required. */
@Component
public class Catalog {
    private final List<SourceDocument> documents;
    private final List<ParentChunk> parents;
    private final List<ChildChunk> children;
    private final Map<String, ParentChunk> parentById;
    private final Map<String, ChildChunk> childById;
    public Catalog(MarkdownChunker chunker) throws IOException {
        Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath:knowledge/*.md");
        Arrays.sort(resources, Comparator.comparing(Resource::getFilename));
        if (resources.length == 0) throw new IllegalStateException("No knowledge/*.md documents found");
        List<ParsedDocument> parsed = new ArrayList<>();
        for (Resource r : resources) {
            String name = Objects.requireNonNull(r.getFilename());
            parsed.add(chunker.parse(name.replaceFirst("\\.md$", ""), name, r.getContentAsString(StandardCharsets.UTF_8)));
        }
        documents = parsed.stream().map(ParsedDocument::document).toList();
        parents = parsed.stream().flatMap(p -> p.parents().stream()).toList();
        children = parsed.stream().flatMap(p -> p.children().stream()).toList();
        parentById = parents.stream().collect(Collectors.toUnmodifiableMap(ParentChunk::id, Function.identity()));
        childById = children.stream().collect(Collectors.toUnmodifiableMap(ChildChunk::id, Function.identity()));
    }
    public List<SourceDocument> documents() { return documents; }
    public List<ParentChunk> parents() { return parents; }
    public List<ChildChunk> children() { return children; }
    public ParentChunk parent(String id) { return require(parentById, id); }
    public ChildChunk child(String id) { return require(childById, id); }
    private static <T> T require(Map<String,T> map, String id) {
        T found = map.get(id);
        if (found == null) throw new IllegalStateException("Index points to unknown source unit: " + id);
        return found;
    }
}
