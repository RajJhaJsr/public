package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.util.*;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

class IngestionTests {
  @Test
  void markdownPreservesTableCodeNegationAndLocators() {
    var p =
        new Readers("", true)
            .markdown(
                "# Policy\n## Conditions\nDo not restart during settlement.\n\n| Code | Amount USD |\n|---|---|\n| PAY-00127 | 25000 |\n\n```java\nreturn false;\n```\n"
                    .getBytes());
    assertTrue(
        p.blocks().stream()
            .anyMatch(b -> b.kind().equals("TABLE") && b.headers().contains("Amount USD")));
    assertTrue(
        p.blocks().stream()
            .anyMatch(b -> b.kind().equals("CODE") && b.text().contains("return false")));
    assertTrue(p.blocks().stream().allMatch(b -> b.locator().lineStart() > 0));
  }

  @Test
  void docxPreservesTableHeaderAndStableAnchors() throws Exception {
    byte[] bytes;
    try (var doc = new XWPFDocument();
        var out = new ByteArrayOutputStream()) {
      doc.createParagraph().createRun().setText("Do not restart while settlement is active.");
      var table = doc.createTable(2, 2);
      table.getRow(0).getCell(0).setText("Code");
      table.getRow(0).getCell(1).setText("Amount USD");
      table.getRow(1).getCell(0).setText("PAY-00127");
      table.getRow(1).getCell(1).setText("25000");
      doc.write(out);
      bytes = out.toByteArray();
    }
    Parsed p = new Readers("", true).read("policy.docx", bytes);
    assertEquals("DOCX", p.blocks().getFirst().locator().format());
    assertTrue(
        p.blocks().stream()
            .anyMatch(b -> b.kind().equals("TABLE") && b.headers().contains("Amount USD")));
  }

  @Test
  void simplePdfPageLocatorAndScannedPdfQuarantine() throws Exception {
    try (var doc = new PDDocument();
        var out = new ByteArrayOutputStream()) {
      var page = new PDPage();
      doc.addPage(page);
      try (var content = new PDPageContentStream(doc, page)) {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        content.newLineAtOffset(40, 700);
        content.showText("Operations Lead approval is required.");
        content.endText();
      }
      doc.save(out);
      Parsed p = new Readers("", true).read("policy.pdf", out.toByteArray());
      assertEquals(1, p.blocks().getFirst().locator().page());
      assertTrue(p.findings().contains("SIMPLE_PDF_LAYOUT_NOT_VERIFIED"));
    }
    try (var doc = new PDDocument();
        var out = new ByteArrayOutputStream()) {
      doc.addPage(new PDPage());
      doc.save(out);
      assertThrows(Failure.class, () -> new Readers("", true).read("scan.pdf", out.toByteArray()));
    }
  }

  @Test
  void invalidTypePathAndNoSilentBinaryFallback() {
    var r = new Readers("", false);
    assertThrows(Failure.class, () -> r.read("../file.md", "text".getBytes()));
    assertThrows(Failure.class, () -> r.read("macro.exe", "text".getBytes()));
    assertThrows(Failure.class, () -> r.read("policy.pdf", "%PDF".getBytes()));
  }

  @Test
  void hierarchicalChunksHaveStableTenantSpecificIds() {
    var parsed = new Readers("", true).markdown(TestRig.SOURCE.getBytes());
    var chunker = new Chunker(new DemoModels(), 600, 1500);
    var a = chunker.chunk("a", "v", "Title", parsed);
    var b = chunker.chunk("a", "v", "Title", parsed);
    var other = chunker.chunk("b", "v", "Title", parsed);
    assertEquals(a, b);
    assertNotEquals(a.children().getFirst().id(), other.children().getFirst().id());
    assertEquals(a.parents().getFirst().id(), a.children().getFirst().parentId());
    assertTrue(a.parents().getFirst().text().contains("Do not restart"));
  }

  @Test
  void longTablesRepeatHeadersAndPreserveEveryRow() {
    StringBuilder md = new StringBuilder("# Policy\n| Code | Control |\n|---|---|\n");
    for (int i = 0; i < 30; i++)
      md.append("| PAY-").append(i).append(" | Approval required for settlement restart |\n");
    var parsed = new Readers("", true).markdown(md.toString().getBytes());
    var chunks = new Chunker(new DemoModels(), 100, 300).chunk("tenant", "v4", "Policy", parsed);
    assertTrue(chunks.children().size() > 1);
    for (Chunk c : chunks.children()) assertTrue(c.text().contains("Code | Control"));
    for (int i = 0; i < 30; i++) {
      String row = "PAY-" + i + " |";
      assertEquals(1, chunks.children().stream().filter(c -> c.text().contains(row)).count(), row);
    }
    assertTrue(chunks.children().stream().allMatch(c -> c.tokens() <= 100));
  }

  @Test
  void oversizeAtomicClauseCannotBeSilentlyTruncated() {
    var p = new Readers("", true).markdown(("# Heading\n" + "atomic ".repeat(500)).getBytes());
    assertThrows(
        Failure.class, () -> new Chunker(new DemoModels(), 50, 100).chunk("t", "v", "Title", p));
  }

  @Test
  void ingestionIdempotencyAndImmutableVersions() throws Exception {
    try (var r = new TestRig()) {
      String a = r.seed();
      String b = r.seed();
      assertEquals(a, b);
      assertEquals(
          1, r.db.jdbc.queryForObject("SELECT count(*) FROM document_version", Integer.class));
      var request =
          new IngestRequest(
              "runbook",
              "v4",
              "Title",
              "ACH-INTAKE",
              "runbook.md",
              Base64.getEncoder().encodeToString("# Changed\nDifferent text.".getBytes()),
              List.of("admin", "analyst", "reviewer"),
              0,
              true);
      var job = r.ingestion.submit(TestRig.ADMIN, request);
      r.ingestion.launch(job.id());
      assertEquals("QUARANTINED", r.ingestion.status(TestRig.ADMIN, job.id()).state());
      assertEquals(
          1,
          r.db.jdbc.queryForObject(
              "SELECT count(*) FROM document_version WHERE state='ACTIVE'", Integer.class));
    }
  }
}
