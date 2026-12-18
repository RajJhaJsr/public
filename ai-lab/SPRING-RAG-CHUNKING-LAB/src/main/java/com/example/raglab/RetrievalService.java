package com.example.raglab;
import com.example.raglab.Knowledge.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Lesson 3: search children, resolve parents if requested, deduplicate and bound context. */
@Service
public class RetrievalService {
    private final Catalog catalog;
    private final ChildSearch search;
    private final LabProperties limits;
    public RetrievalService(Catalog catalog, ChildSearch search, LabProperties limits) {
        this.catalog=catalog; this.search=search; this.limits=limits;
    }
    public RetrievalResult retrieve(String query, RetrievalMode mode, int topK) {
        check(query, topK);
        return build(query.strip(), mode, search.search(query, topK));
    }
    public Comparison compare(String query, int topK) {
        check(query, topK);
        // One search, two context builders: both modes start with exactly the same hits.
        List<SearchHit> hits=search.search(query, topK);
        return new Comparison(build(query.strip(),RetrievalMode.STRUCTURAL,hits),build(query.strip(),RetrievalMode.PARENT_CHILD,hits));
    }
    private RetrievalResult build(String query, RetrievalMode mode, List<SearchHit> hits) {
        if(mode==null) throw new IllegalArgumentException("A retrieval mode is required");
        Map<String,Evidence> unique=new LinkedHashMap<>();
        for(SearchHit hit:hits) {
            ChildChunk c=catalog.child(hit.child().id());
            if(!c.version().equals(hit.child().version())) throw new IllegalStateException("Stale child version in search results");
            if(mode==RetrievalMode.STRUCTURAL) {
                unique.putIfAbsent(c.id(),new Evidence("",c.id(),c.documentId(),c.version(),c.source(),c.headingPath(),c.text(),c.startLine(),c.endLine()));
            } else {
                ParentChunk p=catalog.parent(c.parentId());
                if(!p.version().equals(c.version()) || !p.documentId().equals(c.documentId()))
                    throw new IllegalStateException("Child and parent must belong to the same document version");
                unique.putIfAbsent(p.id(),new Evidence("",p.id(),p.documentId(),p.version(),p.source(),p.headingPath(),p.text(),p.startLine(),p.endLine()));
            }
        }
        List<Evidence> selected=new ArrayList<>();
        List<String> omitted=new ArrayList<>();
        StringBuilder context=new StringBuilder();
        for(Evidence e:unique.values()) {
            Evidence labelled=new Evidence("S"+(selected.size()+1),e.unitId(),e.documentId(),e.version(),e.source(),e.headingPath(),e.text(),e.startLine(),e.endLine());
            String serialized=serialize(labelled);
            if(context.length()+serialized.length()>limits.maxContextCharacters()) {
                omitted.add(e.unitId()); // Whole units: never cut a table or exception halfway through.
                continue;
            }
            context.append(serialized); selected.add(labelled);
        }
        List<String> trace=List.of("SEARCH_CHILDREN: "+search.method()+"; returned "+hits.size()+" child hits",
                mode==RetrievalMode.STRUCTURAL?"SELECT_CHILD_CONTENT":"RESOLVE_VERSION_MATCHED_PARENTS",
                "DEDUPLICATE: "+unique.size()+" unique evidence units",
                "CONTEXT_BUDGET: "+selected.size()+" included; "+omitted.size()+" omitted",
                "LABEL_SOURCES: citations identify source content, not embedding vectors");
        return new RetrievalResult(query,mode,search.method(),List.copyOf(hits),List.copyOf(selected),List.copyOf(omitted),context.length(),context.toString(),trace);
    }
    private static String serialize(Evidence e) {
        return "["+e.citationId()+"]\nSource: "+e.source()+"; version: "+e.version()+"; source lines: "+e.startLine()+"-"+e.endLine()
                +"\nSection: "+String.join(" / ",e.headingPath())+"\n"+e.text()+"\n\n";
    }
    private static void check(String query,int topK) {
        if(query==null||query.isBlank()||query.length()>1200) throw new IllegalArgumentException("query must contain 1-1200 characters");
        if(topK<1||topK>10) throw new IllegalArgumentException("topK must be between 1 and 10");
    }
}
