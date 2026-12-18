package com.example.raglab;
import com.example.raglab.Knowledge.*;
import org.junit.jupiter.api.*;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class RetrievalServiceTest {
    private final LabProperties limits=new LabProperties(1800,10000,22000,0.15);
    private Catalog catalog;
    private KeywordChildSearch keyword;
    private RetrievalService retrieval;
    @BeforeEach void setup() throws Exception {
        catalog=new Catalog(new MarkdownChunker(limits)); keyword=new KeywordChildSearch(catalog);
        retrieval=new RetrievalService(catalog,keyword,limits);
    }
    @Test void comparisonFindsCallbackAndAddsOnlyItsParentContext() {
        var r=retrieval.compare("client callback verification",1);
        assertThat(r.structural().childHits()).isEqualTo(r.parentChild().childHits()).hasSize(1);
        assertThat(r.structural().context()).contains("registered contact").doesNotContain("prohibits release");
        assertThat(r.parentChild().context()).contains("registered contact","two different authorized reviewers","prohibits release").doesNotContain("Duplicate ACH investigation");
    }
    @Test void comparisonExecutesSearchOnlyOnce() {
        var search=new StubSearch(keyword.search("callback",1));
        new RetrievalService(catalog,search,limits).compare("callback",1);
        assertThat(search.calls).isEqualTo(1);
    }
    @Test void multipleSiblingsProduceOneParentAndOneCitation() {
        var children=catalog.children().stream().filter(c->c.source().equals("wire-review.md")&&c.headingPath().get(1).equals("New-beneficiary wire review")).limit(3).toList();
        var search=new StubSearch(children.stream().map(c->new SearchHit(c,1)).toList());
        var r=new RetrievalService(catalog,search,limits).retrieve("review",RetrievalMode.PARENT_CHILD,3);
        assertThat(r.childHits()).hasSize(3); assertThat(r.evidence()).hasSize(1);
        assertThat(r.evidence().get(0).citationId()).isEqualTo("S1");
    }
    @Test void unrelatedQueryReturnsNoEvidenceInKeywordDemo() {
        var r=retrieval.retrieve("photosynthesis chlorophyll",RetrievalMode.PARENT_CHILD,3);
        assertThat(r.evidence()).isEmpty(); assertThat(r.context()).isEmpty();
    }
    @Test void contextBudgetOmitsWholeParentRatherThanCuttingOffException() {
        var r=new RetrievalService(catalog,keyword,new LabProperties(1800,10000,100,0.15)).retrieve("callback",RetrievalMode.PARENT_CHILD,1);
        assertThat(r.evidence()).isEmpty(); assertThat(r.omittedUnitIds()).hasSize(1); assertThat(r.contextCharacters()).isZero();
    }
    @Test void tableQueryReturnsUnitsHeadersAndOverride() {
        var r=retrieval.retrieve("threshold table",RetrievalMode.STRUCTURAL,1);
        assertThat(r.context()).contains("Historical window","USD 250,000","Note: A confirmed negative-list match");
    }
    @Test void rejectsInvalidQueryAndTopK() {
        assertThatThrownBy(()->retrieval.compare(" ",1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->retrieval.compare("callback",11)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void rejectsStaleChildVersion() {
        var r=catalog.children().get(0);
        var stale=new ChildChunk(r.id(),r.parentId(),r.documentId(),"old",r.source(),r.headingPath(),r.contentTypes(),r.text(),r.startLine(),r.endLine());
        assertThatThrownBy(()->new RetrievalService(catalog,new StubSearch(List.of(new SearchHit(stale,1))),limits)
                .retrieve("test",RetrievalMode.PARENT_CHILD,1)).isInstanceOf(IllegalStateException.class).hasMessageContaining("Stale");
    }
    private static final class StubSearch implements ChildSearch {
        private final List<SearchHit> hits; private int calls;
        private StubSearch(List<SearchHit> hits) {this.hits=hits;}
        @Override public List<SearchHit> search(String query,int topK) {calls++; return hits;}
        @Override public String method() {return "TEST_FIXTURE";}
    }
}
