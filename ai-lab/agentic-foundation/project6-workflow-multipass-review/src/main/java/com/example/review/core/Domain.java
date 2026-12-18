package com.example.review.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Structured data exchanged by workflow steps, not chain-of-thought.
 */
public final class Domain {
    private Domain() {
    }

    public enum Category {FINANCIAL, STRATEGIC_FIT, DELIVERY, ASSUMPTION, PRESENTATION}

    public enum Severity {CRITICAL, HIGH, MEDIUM, LOW}

    public enum Route {FINANCIAL, STRATEGIC, FULL}

    public enum Disposition {CONFIRMED, REJECTED, UNCERTAIN}

    public enum ReviewRoute {REPORT, HUMAN_REVIEW, DISMISSED}

    public record Evidence(String file, int line, String excerpt) {
    }

    public record Finding(String id, Category category, Severity severity, Evidence evidence,
                          List<Evidence> related, String issue, String impact, String suggestedFix,
                          String detectedPattern, double confidence) {
        public Finding {
            related = List.copyOf(related);
        }

        public String key() {
            return evidence.file() + ":" + evidence.line() + ":" + detectedPattern;
        }
    }

    public record Findings(List<Finding> findings) {
        public Findings {
            findings = List.copyOf(findings);
        }
    }

    public record Routing(Route route) {
    }

    public record Verdict(Disposition disposition, double confidence, String reason) {
    }

    public record Review(Finding finding, Verdict verdict, ReviewRoute route) {
    }

    public record Failure(String task, String reason) {
    }

    public record Report(List<Review> reviews, List<Failure> failures, List<String> completed) {
        public Report {
            reviews = List.copyOf(reviews);
            failures = List.copyOf(failures);
            completed = List.copyOf(completed);
        }

        public boolean complete() {
            return failures.isEmpty();
        }
    }

    public record BusinessDocument(String name, String text, List<String> dependencies) {
        public BusinessDocument {
            dependencies = List.copyOf(dependencies);
        }

        public Evidence evidence(String exactFragment) {
            var lines = text.lines().toList();
            for (int i = 0; i < lines.size(); i++)
                if (lines.get(i).contains(exactFragment)) return new Evidence(name, i + 1, lines.get(i).strip());
            throw new IllegalArgumentException("Anchor missing: " + name + " " + exactFragment);
        }

        public String numbered() {
            var lines = text.lines().toList();
            var out = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) out.append(i + 1).append(": ").append(lines.get(i)).append('\n');
            return out.toString();
        }
    }

    public static final class CaseDocuments {
        private final Map<String, BusinessDocument> files;

        public CaseDocuments(List<BusinessDocument> sources) {
            var m = new LinkedHashMap<String, BusinessDocument>();
            for (var s : sources)
                if (m.putIfAbsent(s.name(), s) != null) throw new IllegalArgumentException("Duplicate business document");
            for (var s : sources)
                for (var d : s.dependencies())
                    if (!m.containsKey(d)) throw new IllegalArgumentException("Unknown related document: " + d);
            files = Collections.unmodifiableMap(m);
        }

        public BusinessDocument file(String name) {
            var s = files.get(name);
            if (s == null) throw new IllegalArgumentException("Unknown business document: " + name);
            return s;
        }

        public List<BusinessDocument> files() {
            return List.copyOf(files.values());
        }

        public boolean valid(Evidence e) {
            if (e == null || !files.containsKey(e.file()) || e.line() < 1 || e.excerpt() == null || e.excerpt().isBlank())
                return false;
            var lines = file(e.file()).text().lines().toList();
            return e.line() <= lines.size() && lines.get(e.line() - 1).strip().equals(e.excerpt());
        }

        public String context(Collection<String> names) {
            var b = new StringBuilder();
            for (var name : names) {
                var f = file(name);
                b.append("\nDOCUMENT ").append(name).append('\n').append(f.numbered());
            }
            return b.toString();
        }

        public static CaseDocuments sample() {
            return new CaseDocuments(List.of(
                    load("BusinessCase.md", List.of("VendorProposal.md")),
                    load("VendorProposal.md", List.of("FinanceModel.md")),
                    load("FinanceModel.md", List.of())));
        }

        private static BusinessDocument load(String name, List<String> deps) {
            try (var in = Domain.class.getResourceAsStream("/fixtures/" + name)) {
                if (in == null) throw new IllegalStateException("Missing fixture " + name);
                return new BusinessDocument(name, new String(in.readAllBytes(), StandardCharsets.UTF_8), deps);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
    }
}
