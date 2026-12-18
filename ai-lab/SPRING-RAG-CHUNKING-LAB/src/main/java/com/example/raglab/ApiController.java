package com.example.raglab;
import com.example.raglab.Knowledge.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class ApiController {
    private final Catalog catalog;
    private final ChildSearch search;
    private final RetrievalService retrieval;
    private final RagService rag;
    public ApiController(Catalog catalog,ChildSearch search,RetrievalService retrieval,RagService rag) {
        this.catalog=catalog; this.search=search; this.retrieval=retrieval; this.rag=rag;
    }
    @GetMapping("/status") public Map<String,Object> status() {
        return Map.of("application","Spring RAG Chunking Lab","searchMethod",search.method(),"generationEnabled",rag.enabled(),
                "documents",catalog.documents().size(),"parents",catalog.parents().size(),"children",catalog.children().size(),"data","Fictional training documents; no live payment data");
    }
    @GetMapping("/documents") public List<SourceDocument> documents() { return catalog.documents(); }
    @GetMapping("/children") public List<ChildChunk> children(@RequestParam(required=false) String documentId) {
        return catalog.children().stream().filter(c->documentId==null||c.documentId().equals(documentId)).toList();
    }
    @GetMapping("/parents") public List<ParentChunk> parents(@RequestParam(required=false) String documentId) {
        return catalog.parents().stream().filter(p->documentId==null||p.documentId().equals(documentId)).toList();
    }
    @PostMapping("/retrieve") public RetrievalResult retrieve(@Valid @RequestBody Question r) { return retrieval.retrieve(r.query(),r.mode(),r.topK()); }
    @PostMapping("/compare") public Comparison compare(@Valid @RequestBody ComparisonQuestion r) { return retrieval.compare(r.query(),r.topK()); }
    @PostMapping("/ask") public Answer ask(@Valid @RequestBody Question r) { return rag.ask(r.query(),r.mode(),r.topK()); }
    public record Question(@NotBlank @Size(max=1200) String query,RetrievalMode mode,@Min(1) @Max(10) Integer topK) {
        public Question { if(mode==null) mode=RetrievalMode.PARENT_CHILD; if(topK==null) topK=3; }
    }
    public record ComparisonQuestion(@NotBlank @Size(max=1200) String query,@Min(1) @Max(10) Integer topK) {
        public ComparisonQuestion { if(topK==null) topK=1; }
    }
}
