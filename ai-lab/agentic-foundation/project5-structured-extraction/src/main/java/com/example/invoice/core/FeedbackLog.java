package com.example.invoice.core;

import java.nio.file.*;
import java.io.*;
import java.util.*;

public final class FeedbackLog {
    public record Feedback(String documentId, String detectedPattern, boolean dismissed) {
    }

    public record Counts(long findings, long dismissed) {
        public double dismissalRate() {
            return findings == 0 ? 0 : (double) dismissed / findings;
        }
    }

    public static void append(Path file, Feedback f) throws IOException {
        for (String value : List.of(f.documentId(), f.detectedPattern()))
            if (!value.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid log key");
        Files.writeString(file, f.documentId() + "\t" + f.detectedPattern() + "\t" + f.dismissed() + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    public static Map<String, Counts> summarize(Path file) throws IOException {
        Map<String, Counts> out = new TreeMap<>();
        for (String row : Files.readAllLines(file)) {
            var p = row.split("\t", -1);
            if (p.length != 3 || !(p[2].equals("true") || p[2].equals("false")))
                throw new IOException("Invalid feedback row");
            var c = out.getOrDefault(p[1], new Counts(0, 0));
            out.put(p[1], new Counts(c.findings() + 1, c.dismissed() + (Boolean.parseBoolean(p[2]) ? 1 : 0)));
        }
        return out;
    }
}
