package com.example.raglab;

import com.example.raglab.Knowledge.*;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.*;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Lesson 1: parse an AST, then use structural boundaries. H1=title, H2=parent, H3=child topic. */
@Component
public class MarkdownChunker {
    private final LabProperties limits;
    public MarkdownChunker(LabProperties limits) { this.limits = limits; }

    public ParsedDocument parse(String documentId, String source, String markdown) {
        String normalized = markdown.replace("\r\n", "\n").replace('\r', '\n');
        List<String> lines = normalized.lines().toList();
        Parser parser = Parser.builder().extensions(List.of(TablesExtension.create()))
                .includeSourceSpans(IncludeSourceSpans.BLOCKS).build();
        Node root = parser.parse(normalized);
        List<Section> sections = new ArrayList<>();
        String title = null;
        Section section = null;
        Leaf leaf = null;
        for (Node node = root.getFirstChild(); node != null; node = node.getNext()) {
            if (node instanceof Heading heading) {
                String label = headingText(heading);
                int line = firstLine(node);
                switch (heading.getLevel()) {
                    case 1 -> {
                        if (title != null || !sections.isEmpty()) fail(source, "Use exactly one H1 title at the start");
                        title = label;
                    }
                    case 2 -> {
                        if (title == null) fail(source, "An H1 title must precede H2 sections");
                        if (section != null) section.end = line - 1;
                        section = new Section(label, line, lines.size());
                        sections.add(section);
                        leaf = new Leaf(List.of(title, label));
                        section.leaves.add(leaf);
                    }
                    case 3 -> {
                        if (section == null) fail(source, "An H3 subsection needs an H2 parent");
                        leaf = new Leaf(List.of(title, section.title, label));
                        section.leaves.add(leaf);
                    }
                    default -> fail(source, "This lab supports H1/H2/H3; deeper headings require extending the parser");
                }
            } else {
                if (leaf == null) fail(source, "Put content inside an H2 section (after the H1 title)");
                int start = firstLine(node), end = lastLine(node);
                leaf.blocks.add(new Block(kind(node, source), slice(lines, start, end), start, end));
            }
        }
        if (title == null || sections.isEmpty()) fail(source, "At least one H1 title and one H2 section are required");
        String version = hash(normalized);
        var parents = new ArrayList<ParentChunk>();
        var children = new ArrayList<ChildChunk>();
        for (int i = 0; i < sections.size(); i++) {
            Section s = sections.get(i);
            String parentId = documentId + "@" + version + ":p" + (i + 1);
            ParentChunk parent = new ParentChunk(parentId, documentId, version, source,
                    List.of(title, s.title), slice(lines, s.start, s.end).strip(), s.start, s.end);
            if (parent.searchText().length() > limits.maxParentCharacters())
                fail(source, "Parent '" + s.title + "' exceeds max-parent-characters; divide it into smaller H2 sections");
            int number = 0;
            for (Leaf l : s.leaves) for (Piece p : splitLeaf(l, source))
                children.add(new ChildChunk(parentId + ":c" + (++number), parentId, documentId,
                        version, source, l.path, p.types, p.text, p.start, p.end));
            if (number == 0) fail(source, "Empty H2 section: " + s.title);
            parents.add(parent);
        }
        return new ParsedDocument(new SourceDocument(documentId, title, version, source, normalized),
                List.copyOf(parents), List.copyOf(children));
    }

    private List<Piece> splitLeaf(Leaf leaf, String source) {
        if (leaf.blocks.isEmpty()) return List.of();
        int budget = limits.maxChildCharacters() - String.join(" / ", leaf.path).length() - 2;
        Piece complete = piece(leaf.blocks);
        if (complete.text.length() <= budget) return List.of(complete);
        List<Block> tables = leaf.blocks.stream().filter(b -> b.kind.equals("table")).toList();
        if (!tables.isEmpty()) {
            if (tables.size() != 1 || leaf.blocks.stream().anyMatch(b -> !Set.of("table", "paragraph").contains(b.kind)))
                fail(source, "Put each oversized table in its own H3 subsection with optional scope/note paragraphs");
            return splitTable(leaf, tables.get(0), budget, source);
        }
        // Atomic paragraphs/lists/code are packed without cutting a statement halfway through.
        List<Piece> result = new ArrayList<>();
        List<Block> pending = new ArrayList<>();
        for (Block block : leaf.blocks) {
            if (block.text.length() > budget)
                fail(source, "Oversized " + block.kind + " at line " + block.start + "; restructure the source or raise the limit");
            List<Block> candidate = new ArrayList<>(pending);
            candidate.add(block);
            if (!pending.isEmpty() && piece(candidate).text.length() > budget) {
                result.add(piece(pending)); pending.clear();
            }
            pending.add(block);
        }
        if (!pending.isEmpty()) result.add(piece(pending));
        return result;
    }

    private List<Piece> splitTable(Leaf leaf, Block table, int budget, String source) {
        int index = leaf.blocks.indexOf(table);
        String before = join(leaf.blocks.subList(0, index));
        String after = join(leaf.blocks.subList(index + 1, leaf.blocks.size()));
        List<String> lines = table.text.lines().toList();
        if (lines.size() < 3) fail(source, "Oversized table has no splittable data rows");
        String header = lines.get(0) + "\n" + lines.get(1);
        List<Piece> result = new ArrayList<>();
        List<String> rows = new ArrayList<>();
        for (String row : lines.subList(2, lines.size())) {
            var candidate = new ArrayList<>(rows); candidate.add(row);
            if (tableText(before, header, candidate, after).length() > budget) {
                if (rows.isEmpty()) fail(source, "A table row plus its headers/scope/notes exceeds the child budget");
                result.add(tablePiece(leaf, tableText(before, header, rows, after))); rows.clear();
                if (tableText(before, header, List.of(row), after).length() > budget)
                    fail(source, "A table row plus its headers/scope/notes exceeds the child budget");
            }
            rows.add(row);
        }
        if (!rows.isEmpty()) result.add(tablePiece(leaf, tableText(before, header, rows, after)));
        return result;
    }
    private static Piece tablePiece(Leaf leaf, String text) {
        // Bounding source range: repeated headers/notes make split table content non-contiguous.
        return new Piece(text, List.of("table", "paragraph"), leaf.blocks.get(0).start,
                leaf.blocks.get(leaf.blocks.size() - 1).end);
    }
    private static String tableText(String before, String header, List<String> rows, String after) {
        return (before + "\n\n" + header + "\n" + String.join("\n", rows) + "\n\n" + after).strip();
    }
    private static Piece piece(List<Block> blocks) {
        return new Piece(join(blocks), blocks.stream().map(b -> b.kind).distinct().toList(), blocks.get(0).start, blocks.get(blocks.size()-1).end);
    }
    private static String join(List<Block> blocks) { return String.join("\n\n", blocks.stream().map(b -> b.text).toList()); }
    private static String slice(List<String> lines, int start, int end) { return String.join("\n", lines.subList(start - 1, end)); }
    private static int firstLine(Node n) { return spans(n).stream().mapToInt(SourceSpan::getLineIndex).min().orElseThrow() + 1; }
    private static int lastLine(Node n) { return spans(n).stream().mapToInt(SourceSpan::getLineIndex).max().orElseThrow() + 1; }
    private static List<SourceSpan> spans(Node node) {
        List<SourceSpan> result = new ArrayList<>(node.getSourceSpans());
        for (Node c = node.getFirstChild(); c != null; c = c.getNext()) result.addAll(spans(c));
        return result;
    }
    private static String kind(Node n, String source) {
        if (n instanceof TableBlock) return "table";
        if (n instanceof Paragraph) return "paragraph";
        if (n instanceof ListBlock) return "list";
        if (n instanceof FencedCodeBlock) return "code";
        if (n instanceof ThematicBreak) return "divider";
        fail(source, "Unsupported top-level block: " + n.getClass().getSimpleName());
        throw new IllegalStateException("unreachable");
    }
    private static String headingText(Heading heading) {
        StringBuilder value = new StringBuilder();
        heading.accept(new AbstractVisitor() {
            @Override public void visit(Text t) { value.append(t.getLiteral()); }
            @Override public void visit(Code c) { value.append(c.getLiteral()); }
        });
        return value.toString();
    }
    private static String hash(String text) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))).substring(0,12); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static void fail(String source, String message) { throw new IllegalArgumentException(source + ": " + message); }
    private record Block(String kind, String text, int start, int end) {}
    private record Piece(String text, List<String> types, int start, int end) {}
    private static final class Leaf {
        final List<String> path;
        final List<Block> blocks = new ArrayList<>();
        Leaf(List<String> path) { this.path = List.copyOf(path); }
    }
    private static final class Section {
        final String title; final int start; int end;
        final List<Leaf> leaves = new ArrayList<>();
        Section(String title, int start, int end) { this.title = title; this.start = start; this.end = end; }
    }
}
