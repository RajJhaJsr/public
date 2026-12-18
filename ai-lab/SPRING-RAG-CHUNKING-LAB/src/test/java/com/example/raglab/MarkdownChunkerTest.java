package com.example.raglab;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

class MarkdownChunkerTest {
    private final MarkdownChunker chunker=new MarkdownChunker(new LabProperties(1800,10000,22000,0.15));
    private String source(String name) throws Exception {
        try(var in=getClass().getResourceAsStream("/knowledge/"+name)) { return new String(in.readAllBytes(),StandardCharsets.UTF_8); }
    }
    @Test void preservesHeadingPathsAndCorrectParentLinks() throws Exception {
        var parsed=chunker.parse("wire","wire-review.md",source("wire-review.md"));
        var callback=parsed.children().stream().filter(c->c.text().contains("For client callback verification")).findFirst().orElseThrow();
        assertThat(callback.headingPath()).containsExactly("Wholesale Wire Review Manual","New-beneficiary wire review","Client callback verification");
        var parent=parsed.parents().stream().filter(p->p.id().equals(callback.parentId())).findFirst().orElseThrow();
        assertThat(parent.text()).contains("two different authorized reviewers","prohibits release");
        assertThat(callback.text()).doesNotContain("prohibits release");
        assertThat(callback.version()).isEqualTo(parent.version());
    }
    @Test void keepsSmallTableScopeHeadersUnitsAndNoteTogether() throws Exception {
        var parsed=chunker.parse("wire","wire-review.md",source("wire-review.md"));
        var table=parsed.children().stream().filter(c->c.contentTypes().contains("table")).findFirst().orElseThrow();
        assertThat(table.text()).contains("outgoing USD wires","Historical window","USD 250,000","USD 1,000,000","Note: A confirmed negative-list match");
    }
    @Test void keepsOrderedListAndItsIntroductionTogether() throws Exception {
        var parsed=chunker.parse("wire","wire-review.md",source("wire-review.md"));
        var checklist=parsed.children().stream().filter(c->c.contentTypes().contains("list")).findFirst().orElseThrow();
        assertThat(checklist.text()).contains("Keep this checklist","1. Record","5. Record");
        assertThat(checklist.text().indexOf("1. Record")).isLessThan(checklist.text().indexOf("5. Record"));
    }
    @Test void keepsFencedCodeWholeAndDoesNotInterpretItsHashAsAHeading() {
        var parsed=chunker.parse("example","example.md","# Manual\n\n## Example\n\n### Code\n\n```text\n# not a heading\nx = 1\n```\n");
        assertThat(parsed.children()).hasSize(1);
        assertThat(parsed.children().get(0).text()).isEqualTo("```text\n# not a heading\nx = 1\n```");
        assertThat(parsed.children().get(0).contentTypes()).contains("code");
    }
    @Test void usesStableVersionedIdsAndNormalizesWindowsLineEndings() throws Exception {
        String md=source("ach-operations.md");
        var first=chunker.parse("ach","ach.md",md);
        assertThat(chunker.parse("ach","ach.md",md.replace("\n","\r\n"))).isEqualTo(first);
        var changed=chunker.parse("ach","ach.md",md+"\nNew paragraph.\n");
        assertThat(changed.document().version()).isNotEqualTo(first.document().version());
        assertThat(changed.parents().get(0).id()).isNotEqualTo(first.parents().get(0).id());
    }
    @Test void repeatsTableHeadersScopeAndNotesWithoutLosingOrDuplicatingRows() {
        var small=new MarkdownChunker(new LabProperties(360,10000,22000,0.15));
        var md=new StringBuilder("# Manual\n\n## Fees\n\n### Prices\n\nAmounts are USD per transaction.\n\n| Product | Fee |\n| --- | --- |\n");
        for(int i=1;i<=20;i++) md.append("| PRODUCT-").append(i).append(" | ").append(i*10).append(" |\n");
        md.append("\nNote: International services are excluded.\n");
        var parsed=small.parse("fees","fees.md",md.toString());
        assertThat(parsed.children().size()).isGreaterThan(1);
        parsed.children().forEach(c->{
            assertThat(c.searchText().length()).isLessThanOrEqualTo(360);
            assertThat(c.text()).contains("| Product | Fee |","Amounts are USD","Note: International services");
        });
        List<String> rows=parsed.children().stream().flatMap(c->c.text().lines()).filter(l->l.startsWith("| PRODUCT-")).toList();
        assertThat(rows).hasSize(20).doesNotHaveDuplicates();
    }
    @Test void splitsLongSubsectionBetweenParagraphsWithoutMixingTopics() {
        var small=new MarkdownChunker(new LabProperties(200,10000,22000,0.15));
        String p="A complete sentence about a single procedure. ".repeat(2).strip();
        var parsed=small.parse("doc","doc.md","# Manual\n\n## Wires\n\n### Review\n\n"+p+"\n\n"+p+"\n\n## ACH\n\nUnrelated topic.\n");
        assertThat(parsed.children()).hasSize(3);
        assertThat(parsed.children().get(0).text()).isEqualTo(p);
        assertThat(parsed.children().get(1).text()).isEqualTo(p);
        assertThat(parsed.children().get(0).parentId()).isEqualTo(parsed.children().get(1).parentId());
        assertThat(parsed.children().get(2).parentId()).isNotEqualTo(parsed.children().get(0).parentId());
    }
    @Test void rejectsOversizedAtomicBlockInsteadOfTruncatingIt() {
        var small=new MarkdownChunker(new LabProperties(150,10000,22000,0.15));
        assertThatThrownBy(()->small.parse("doc","doc.md","# Manual\n\n## Scope\n\n"+"word ".repeat(100))).hasMessageContaining("Oversized paragraph");
    }
    @Test void rejectsTableRowThatCannotFitWithRequiredContext() {
        var small=new MarkdownChunker(new LabProperties(150,10000,22000,0.15));
        assertThatThrownBy(()->small.parse("doc","doc.md","# Manual\n\n## Fees\n\n| Product | Fee |\n| --- | --- |\n| "+"X".repeat(200)+" | 10 |\n")).hasMessageContaining("table row");
    }
    @Test void rejectsOversizedParentInsteadOfBuildingUnboundedContext() {
        var small=new MarkdownChunker(new LabProperties(150,200,1000,0.15));
        assertThatThrownBy(()->small.parse("doc","doc.md","# Manual\n\n## Scope\n\n"+"word ".repeat(100))).hasMessageContaining("max-parent-characters");
    }
    @Test void rejectsUnstructuredInputInsteadOfSilentlyDroppingIt() {
        assertThatThrownBy(()->chunker.parse("doc","doc.md","Unstructured text without headings.")).hasMessageContaining("H2 section");
    }
    @Test void sourceRangesLocateTheOriginalContent() throws Exception {
        String md=source("wire-review.md");
        var parsed=chunker.parse("wire","wire-review.md",md);
        List<String> lines=md.lines().toList();
        parsed.children().forEach(c->{
            String original=String.join("\n",lines.subList(c.startLine()-1,c.endLine()));
            for(String line:c.text().lines().filter(s->!s.isBlank()).toList()) assertThat(original).contains(line);
        });
    }
}
