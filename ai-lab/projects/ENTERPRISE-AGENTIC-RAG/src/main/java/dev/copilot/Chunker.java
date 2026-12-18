package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.DocumentTransformer;

/** Source structures are authoritative; unrepresentable atomic units fail ingestion explicitly. */
public final class Chunker implements DocumentTransformer {
  public record Result(List<Chunk> parents, List<Chunk> children) {}

  private final Ports.Tokens tokens;
  private final int childLimit, parentLimit;

  public Chunker(Ports.Tokens tokens, int child, int parent) {
    this.tokens = tokens;
    childLimit = child;
    parentLimit = parent;
  }

  public Result chunk(String tenant, String version, String title, Parsed p) {
    Readers.quality(p);
    var sections = new LinkedHashMap<String, List<Block>>();
    for (Block b : p.blocks())
      for (Block part : segmentTable(b, title + " / " + b.section()))
        sections.computeIfAbsent(part.section(), k -> new ArrayList<>()).add(part);
    var parents = new ArrayList<Chunk>();
    var children = new ArrayList<Chunk>();
    for (var entry : sections.entrySet()) {
      for (var group : pack(entry.getValue(), title + " / " + entry.getKey(), parentLimit)) {
        String id =
            Json.hash(
                List.of(
                    tenant,
                    version,
                    "parent",
                    group.stream().map(Block::id).toList(),
                    "structure-v1"));
        parents.add(make(id, id, version, title, entry.getKey(), group));
        for (var child : pack(group, title + " / " + entry.getKey(), childLimit)) {
          String cid =
              Json.hash(
                  List.of(
                      tenant,
                      version,
                      "child",
                      child.stream().map(Block::id).toList(),
                      "structure-v1"));
          children.add(make(cid, id, version, title, entry.getKey(), child));
        }
      }
    }
    require(!children.isEmpty(), "CHUNKS_EMPTY");
    return new Result(parents, children);
  }

  private List<Block> segmentTable(Block b, String heading) {
    if (tokens.text("embedding", heading + "\n" + b.text()) <= childLimit) return List.of(b);
    if (!b.kind().equals("TABLE") || b.headers().isEmpty())
      throw new Failure("OVERSIZE_ATOMIC_BLOCK_REQUIRES_SEGMENTATION");
    List<Block> parts = new ArrayList<>();
    List<List<String>> rows = new ArrayList<>();
    int start = 0;
    for (int i = 0; i < b.cells().size(); i++) {
      List<String> row = b.cells().get(i);
      if (row.equals(b.headers())) continue;
      var proposed = new ArrayList<>(rows);
      proposed.add(row);
      String value = tableText(b.headers(), proposed);
      require(
          tokens.text("embedding", heading + "\n" + tableText(b.headers(), List.of(row)))
              <= childLimit,
          "TABLE_ROW_TOO_WIDE");
      if (!rows.isEmpty() && tokens.text("embedding", heading + "\n" + value) > childLimit) {
        parts.add(tablePart(b, rows, start, i - 1));
        rows.clear();
        start = i;
      }
      if (rows.isEmpty()) start = i;
      rows.add(row);
    }
    if (!rows.isEmpty()) parts.add(tablePart(b, rows, start, b.cells().size() - 1));
    require(!parts.isEmpty(), "TABLE_ROWS_EMPTY");
    return parts;
  }

  private String tableText(List<String> headers, List<List<String>> rows) {
    return String.join(" | ", headers)
        + "\n"
        + String.join("\n", rows.stream().map(r -> String.join(" | ", r)).toList());
  }

  private Block tablePart(Block b, List<List<String>> rows, int start, int end) {
    Locator l = b.locator();
    return new Block(
        b.id() + "#rows:" + start + "-" + end,
        b.section(),
        b.kind(),
        tableText(b.headers(), rows),
        new Locator(
            l.format(),
            l.anchor() + "#rows:" + start + "-" + end,
            l.page(),
            l.lineStart(),
            l.lineEnd(),
            l.boundingBox()),
        List.copyOf(rows),
        b.headers(),
        b.partition());
  }

  private List<List<Block>> pack(List<Block> blocks, String heading, int limit) {
    List<List<Block>> out = new ArrayList<>();
    var group = new ArrayList<Block>();
    for (Block b : blocks) {
      require(
          tokens.text("embedding", heading + "\n" + b.text()) <= limit,
          "OVERSIZE_ATOMIC_BLOCK_REQUIRES_SEGMENTATION");
      var proposed = new ArrayList<>(group);
      proposed.add(b);
      if (!group.isEmpty() && tokens.text("embedding", heading + "\n" + join(proposed)) > limit) {
        out.add(List.copyOf(group));
        group.clear();
      }
      group.add(b);
    }
    if (!group.isEmpty()) out.add(List.copyOf(group));
    return out;
  }

  private Chunk make(
      String id, String parent, String version, String title, String section, List<Block> bs) {
    String text = join(bs), search = title + " / " + section + "\n" + text;
    return new Chunk(
        id,
        parent,
        version,
        section,
        text,
        search,
        bs.stream().map(Block::id).toList(),
        bs.stream().map(Block::locator).toList(),
        Policy.entities(search),
        tokens.text("embedding", search),
        Json.sha(text));
  }

  private String join(List<Block> bs) {
    return String.join("\n\n", bs.stream().map(Block::text).toList());
  }

  @Override
  public List<Document> apply(List<Document> ds) {
    var out = new ArrayList<Document>();
    for (Document d : ds) {
      var m = d.getMetadata();
      var p = Json.read(Objects.toString(m.get("parsedDocument")), Parsed.class);
      for (Chunk c :
          chunk(
                  Objects.toString(m.get("tenant")),
                  Objects.toString(m.get("versionId")),
                  Objects.toString(m.get("title")),
                  p)
              .children())
        out.add(
            Document.builder()
                .id(c.id())
                .text(c.searchText())
                .metadata(
                    Map.of(
                        "parentId",
                        c.parentId(),
                        "versionId",
                        c.versionId(),
                        "sourceSpans",
                        c.blockIds()))
                .build());
    }
    return out;
  }
}
