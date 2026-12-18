package dev.copilot;

import static dev.copilot.Types.*;

import dev.copilot.Types.Block;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.zip.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.*;
import org.commonmark.ext.gfm.tables.*;
import org.commonmark.node.*;
import org.commonmark.parser.*;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.ByteArrayResource;

public final class Readers {
  private final String endpoint;
  private final boolean fallback;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(3))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();

  public Readers(String endpoint, boolean fallback) {
    this.endpoint = endpoint;
    this.fallback = fallback;
  }

  public Parsed read(String name, byte[] bytes) {
    require(bytes != null && bytes.length > 0 && bytes.length <= 10485760, "SOURCE_BYTE_LIMIT");
    require(
        name != null && name.matches("[A-Za-z0-9._ -]{1,120}") && !name.contains(".."),
        "FILE_NAME");
    String ext = name.toLowerCase(Locale.ROOT);
    if (ext.endsWith(".md")) return markdown(bytes);
    require(ext.endsWith(".pdf") || ext.endsWith(".docx"), "UNSUPPORTED_SOURCE_TYPE");
    if (ext.endsWith(".docx")) checkZip(bytes);
    if (endpoint != null && !endpoint.isBlank()) return docling(name, bytes);
    require(fallback, "DOCLING_REQUIRED");
    return ext.endsWith(".docx") ? docx(bytes) : pdf(bytes);
  }

  private Parsed docling(String name, byte[] bytes) {
    try {
      var req =
          HttpRequest.newBuilder(URI.create(endpoint + "/parse"))
              .timeout(Duration.ofSeconds(60))
              .header("Content-Type", "application/json")
              .POST(
                  HttpRequest.BodyPublishers.ofString(
                      Json.write(
                          Map.of(
                              "filename",
                              name,
                              "contentBase64",
                              Base64.getEncoder().encodeToString(bytes)))))
              .build();
      var res = http.send(req, HttpResponse.BodyHandlers.ofString());
      require(res.statusCode() == 200 && res.body().length() < 4000000, "DOCLING_UNAVAILABLE");
      Parsed p = Json.read(res.body(), Parsed.class);
      require(p.sourceHash().equals(Json.sha(bytes)), "PARSER_SOURCE_HASH");
      quality(p);
      return p;
    } catch (Failure e) {
      throw e;
    } catch (Exception e) {
      throw new Failure("DOCLING_UNAVAILABLE", e);
    }
  }

  public Parsed markdown(byte[] bytes) {
    String text = new String(bytes, StandardCharsets.UTF_8);
    String[] lines = text.split("\n", -1);
    Node root =
        Parser.builder()
            .extensions(List.of(TablesExtension.create()))
            .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
            .build()
            .parse(text);
    List<Block> out = new ArrayList<>();
    List<String> headings = new ArrayList<>();
    int i = 0;
    for (Node n = root.getFirstChild(); n != null; n = n.getNext()) {
      if (n instanceof Heading h) {
        while (headings.size() >= h.getLevel()) headings.removeLast();
        headings.add(plain(h));
        continue;
      }
      if (n.getSourceSpans().isEmpty()) continue;
      int start = n.getSourceSpans().stream().mapToInt(SourceSpan::getLineIndex).min().orElse(0),
          end = n.getSourceSpans().stream().mapToInt(SourceSpan::getLineIndex).max().orElse(start);
      String raw =
          String.join("\n", Arrays.copyOfRange(lines, start, Math.min(end + 1, lines.length)))
              .strip();
      if (raw.isEmpty()) continue;
      var cells = new ArrayList<List<String>>();
      var headers = new ArrayList<String>();
      String kind =
          n instanceof TableBlock
              ? "TABLE"
              : n instanceof FencedCodeBlock || n instanceof IndentedCodeBlock
                  ? "CODE"
                  : n instanceof ListBlock ? "LIST" : "PARAGRAPH";
      if (n instanceof TableBlock)
        n.accept(
            new AbstractVisitor() {
              @Override
              public void visit(CustomNode c) {
                if (c instanceof TableRow row) {
                  var values = new ArrayList<String>();
                  for (Node cell = row.getFirstChild(); cell != null; cell = cell.getNext())
                    values.add(plain(cell));
                  cells.add(values);
                  if (row.getParent() instanceof TableHead) headers.addAll(values);
                }
                visitChildren(c);
              }
            });
      String id = "md:" + (start + 1) + "-" + (end + 1) + ":" + (i++);
      out.add(
          new Block(
              id,
              String.join(" / ", headings),
              kind,
              raw,
              new Locator("MARKDOWN", id, null, start + 1, end + 1, List.of()),
              cells,
              headers,
              "document"));
    }
    Parsed p = new Parsed("commonmark", "0.24.0", Json.sha(bytes), out, List.of(), 0);
    quality(p);
    return p;
  }

  private static String plain(Node n) {
    var b = new StringBuilder();
    n.accept(
        new AbstractVisitor() {
          @Override
          public void visit(Text t) {
            b.append(t.getLiteral());
          }

          @Override
          public void visit(Code c) {
            b.append(c.getLiteral());
          }

          @Override
          public void visit(SoftLineBreak n) {
            b.append(' ');
          }
        });
    return b.toString();
  }

  public Parsed docx(byte[] bytes) {
    try (var doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
      List<Block> out = new ArrayList<>();
      String section = "";
      int i = 0;
      for (IBodyElement element : doc.getBodyElements()) {
        String id = "docx:body:" + (i++);
        var loc = new Locator("DOCX", id, null, null, null, List.of());
        if (element instanceof XWPFParagraph p) {
          if (p.getStyle() != null && p.getStyle().toLowerCase(Locale.ROOT).startsWith("heading")) {
            section = p.getText();
            continue;
          }
          if (!p.getText().isBlank())
            out.add(
                new Block(
                    id, section, "PARAGRAPH", p.getText(), loc, List.of(), List.of(), "document"));
        } else if (element instanceof XWPFTable t) {
          var cells =
              t.getRows().stream()
                  .map(r -> r.getTableCells().stream().map(XWPFTableCell::getText).toList())
                  .toList();
          require(
              !cells.isEmpty() && cells.stream().allMatch(r -> r.size() == cells.getFirst().size()),
              "TABLE_GRID_UNCERTAIN");
          require(
              !t.getCTTbl().xmlText().contains("gridSpan")
                  && !t.getCTTbl().xmlText().contains("vMerge"),
              "COMPLEX_TABLE_REQUIRES_DOCLING");
          out.add(
              new Block(
                  id,
                  section,
                  "TABLE",
                  String.join("\n", cells.stream().map(r -> String.join(" | ", r)).toList()),
                  loc,
                  cells,
                  cells.getFirst(),
                  "document"));
        }
      }
      require(
          !new TikaDocumentReader(new ByteArrayResource(bytes)).get().isEmpty(),
          "TIKA_EXTRACTION_EMPTY");
      Parsed p =
          new Parsed(
              "poi-simple+tika",
              "tika-3.3.1",
              Json.sha(bytes),
              out,
              List.of("SIMPLE_FALLBACK_REQUIRES_SOURCE_REVIEW"),
              0);
      quality(p);
      return p;
    } catch (Failure e) {
      throw e;
    } catch (Exception e) {
      throw new Failure("DOCX_PARSE_FAILED", e);
    }
  }

  public Parsed pdf(byte[] bytes) {
    try (var doc = Loader.loadPDF(bytes)) {
      require(!doc.isEncrypted() && doc.getNumberOfPages() <= 200, "PDF_LIMIT");
      List<Block> out = new ArrayList<>();
      for (int page = 1; page <= doc.getNumberOfPages(); page++) {
        var stripper = new PDFTextStripper();
        stripper.setStartPage(page);
        stripper.setEndPage(page);
        stripper.setSortByPosition(true);
        String text = stripper.getText(doc).strip();
        require(!text.isBlank(), "OCR_REQUIRED");
        String id = "pdf:page:" + page;
        out.add(
            new Block(
                id,
                "Page " + page,
                "PARAGRAPH",
                text,
                new Locator("PDF", id, page, null, null, List.of()),
                List.of(),
                List.of(),
                "document"));
      }
      require(
          !new TikaDocumentReader(new ByteArrayResource(bytes)).get().isEmpty(),
          "TIKA_EXTRACTION_EMPTY");
      Parsed p =
          new Parsed(
              "pdfbox-simple+tika",
              "tika-3.3.1",
              Json.sha(bytes),
              out,
              List.of("SIMPLE_PDF_LAYOUT_NOT_VERIFIED"),
              doc.getNumberOfPages());
      quality(p);
      return p;
    } catch (Failure e) {
      throw e;
    } catch (Exception e) {
      throw new Failure("PDF_PARSE_FAILED", e);
    }
  }

  public static void quality(Parsed p) {
    require(
        p != null && p.blocks() != null && !p.blocks().isEmpty() && p.blocks().size() <= 20000,
        "EXTRACTION_EMPTY_OR_LARGE");
    Set<String> ids = new HashSet<>(), partitions = new HashSet<>();
    for (Block b : p.blocks()) {
      require(
          ids.add(b.id()) && b.locator() != null && b.text() != null && !b.text().isBlank(),
          "EXTRACTION_PROVENANCE");
      partitions.add(b.partition());
      if (b.kind().equals("TABLE"))
        require(
            b.cells() != null
                && !b.cells().isEmpty()
                && b.headers() != null
                && !b.headers().isEmpty(),
            "TABLE_HEADERS_REQUIRED");
    }
    require(
        partitions.equals(Set.of("document")), "SPLIT_RESTRICTED_SECTIONS_INTO_SEPARATE_SOURCES");
  }

  private void checkZip(byte[] bytes) {
    try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      int entries = 0, total = 0;
      byte[] buffer = new byte[8192];
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        require(
            ++entries <= 2000
                && !entry.getName().contains("..")
                && !entry.getName().startsWith("/"),
            "ZIP_LIMIT");
        int n;
        while ((n = zip.read(buffer)) != -1) {
          total += n;
          require(total <= 41943040, "DECOMPRESSION_LIMIT");
        }
      }
    } catch (Failure e) {
      throw e;
    } catch (IOException e) {
      throw new Failure("INVALID_DOCX_ZIP", e);
    }
  }
}
