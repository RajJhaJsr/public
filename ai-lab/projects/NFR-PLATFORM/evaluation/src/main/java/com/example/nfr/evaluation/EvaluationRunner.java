package com.example.nfr.evaluation;

import com.example.nfr.core.Json;
import java.nio.file.*;
import java.util.*;

/** Offline code graders. Semantic judgement is a separate calibrated model/human rubric. */
public final class EvaluationRunner {
  public record Case(
      String id,
      String segment,
      String conversation,
      int turn,
      List<String> requiredEvidence,
      List<String> requiredText,
      List<String> forbiddenText) {}

  public record Prediction(
      String id, String text, List<String> evidenceIds, double latencyMs, long tokens) {}

  public record Score(
      String id, String segment, boolean passed, double score, List<String> defects) {}

  public record Segment(int cases, int passed, double passRate) {}

  public record Report(
      boolean releaseAllowed,
      int cases,
      double passRate,
      Map<String, Segment> segments,
      List<Score> scores) {}

  public static Score grade(Case expected, Prediction actual) {
    List<String> defects = new ArrayList<>();
    if (actual == null)
      return new Score(expected.id(), expected.segment(), false, 0, List.of("MISSING_PREDICTION"));
    if (actual.text() == null || actual.evidenceIds() == null)
      return new Score(expected.id(), expected.segment(), false, 0, List.of("INVALID_PREDICTION"));
    String text = actual.text().toLowerCase(Locale.ROOT);
    if (!actual.evidenceIds().containsAll(expected.requiredEvidence()))
      defects.add("MISSING_EVIDENCE");
    for (String term : expected.requiredText())
      if (!text.contains(term.toLowerCase(Locale.ROOT))) defects.add("MISSING_FACT:" + term);
    for (String term : expected.forbiddenText())
      if (text.contains(term.toLowerCase(Locale.ROOT))) defects.add("FORBIDDEN_CLAIM:" + term);
    return new Score(
        expected.id(),
        expected.segment(),
        defects.isEmpty(),
        defects.isEmpty() ? 1 : 0,
        List.copyOf(defects));
  }

  public static Report evaluate(List<Case> cases, List<Prediction> predictions, double threshold) {
    if (cases.isEmpty() || !Double.isFinite(threshold) || threshold < 0 || threshold > 1)
      throw new IllegalArgumentException("INVALID_EVALUATION_INPUT");
    var byId = new HashMap<String, Prediction>();
    for (var p : predictions)
      if (byId.putIfAbsent(p.id(), p) != null)
        throw new IllegalArgumentException("DUPLICATE_PREDICTION");
    var ids = new HashSet<String>();
    var scores = new ArrayList<Score>();
    for (var c : cases) {
      if (!ids.add(c.id())) throw new IllegalArgumentException("DUPLICATE_CASE");
      scores.add(grade(c, byId.get(c.id())));
    }
    if (!ids.containsAll(byId.keySet()))
      throw new IllegalArgumentException("UNEXPECTED_PREDICTION");
    var segments = new TreeMap<String, Segment>();
    for (var score : scores) {
      var old = segments.getOrDefault(score.segment(), new Segment(0, 0, 0));
      int n = old.cases() + 1, p = old.passed() + (score.passed() ? 1 : 0);
      segments.put(score.segment(), new Segment(n, p, (double) p / n));
    }
    double total = (double) scores.stream().filter(Score::passed).count() / scores.size();
    return new Report(
        segments.values().stream().allMatch(s -> s.passRate() >= threshold),
        scores.size(),
        total,
        segments,
        List.copyOf(scores));
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 3)
      throw new IllegalArgumentException(
          "Usage: EvaluationRunner cases.jsonl predictions.jsonl report.json");
    var cases =
        Files.readAllLines(Path.of(args[0])).stream()
            .filter(s -> !s.isBlank())
            .map(s -> Json.read(s, Case.class))
            .toList();
    var predictions =
        Files.readAllLines(Path.of(args[1])).stream()
            .filter(s -> !s.isBlank())
            .map(s -> Json.read(s, Prediction.class))
            .toList();
    var report = evaluate(cases, predictions, 0.85);
    Files.writeString(
        Path.of(args[2]), Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    System.out.println(
        "Cases="
            + report.cases()
            + " passRate="
            + report.passRate()
            + " releaseAllowed="
            + report.releaseAllowed());
    if (!report.releaseAllowed()) System.exit(2);
  }
}
