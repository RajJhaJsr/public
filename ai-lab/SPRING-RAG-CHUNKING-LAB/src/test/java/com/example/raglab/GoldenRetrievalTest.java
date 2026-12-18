package com.example.raglab;
import com.example.raglab.Knowledge.RetrievalMode;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.*;

/** Synthetic teaching fixtures; not expert-reviewed bank policies or a semantic benchmark. */
class GoldenRetrievalTest {
    static Stream<Map<String,String>> questions() throws Exception {
        try(var in=GoldenRetrievalTest.class.getResourceAsStream("/golden-questions.json")) {
            List<Map<String,String>> cases=JsonPath.read(new String(in.readAllBytes(),StandardCharsets.UTF_8),"$");
            return cases.stream();
        }
    }
    @ParameterizedTest(name="{0}") @MethodSource("questions")
    void expectedParentAndRequiredEvidenceAreRetrievedAtOne(Map<String,String> task) throws Exception {
        var limits=new LabProperties(1800,10000,22000,0.15);
        var catalog=new Catalog(new MarkdownChunker(limits));
        var service=new RetrievalService(catalog,new KeywordChildSearch(catalog),limits);
        var r=service.retrieve(task.get("query"),RetrievalMode.PARENT_CHILD,1);
        if(task.get("parent")==null) assertThat(r.evidence()).isEmpty();
        else {
            assertThat(r.evidence()).hasSize(1);
            assertThat(r.evidence().get(0).headingPath()).contains(task.get("parent"));
            assertThat(r.context()).contains(task.get("required"));
        }
    }
}
