package com.example.nfr.evaluation;

import static com.example.nfr.evaluation.EvaluationRunner.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class EvaluationTest {
  @Test
  void highOverallScoreCannotHideTwoWeakSegments() {
    var cases = new ArrayList<Case>();
    var predictions = new ArrayList<Prediction>();
    for (int i = 0; i < 250; i++) {
      String segment = i < 200 ? "standard" : i < 225 ? "scanned" : "amended";
      String id = "case-" + i;
      cases.add(
          new Case(
              id,
              segment,
              null,
              1,
              List.of("source"),
              List.of("reviewed"),
              List.of("approved automatically")));
      boolean fail = i >= 200 && i % 25 >= 18;
      predictions.add(
          new Prediction(id, fail ? "missing" : "reviewed", List.of("source"), 10, 100));
    }
    var result = evaluate(cases, predictions, 0.85);
    assertTrue(result.passRate() > 0.9);
    assertFalse(result.releaseAllowed());
    assertEquals(0.72, result.segments().get("scanned").passRate(), 0.001);
  }

  @Test
  void multiTurnCasesDetectInventedPriorDetailsAndTopicContamination() {
    var cases =
        List.of(
            new Case(
                "t1",
                "continuity",
                "session",
                1,
                List.of("P123"),
                List.of("pending"),
                List.of("refunded")),
            new Case(
                "t2",
                "topic-shift",
                "session",
                2,
                List.of("policy"),
                List.of("retention"),
                List.of("P123")));
    var predictions =
        List.of(
            new Prediction("t1", "P123 was refunded", List.of("P123"), 1, 10),
            new Prediction("t2", "P123 has retention", List.of("policy"), 1, 10));
    assertFalse(evaluate(cases, predictions, 0.85).releaseAllowed());
  }

  @Test
  void pairedCasesReceiveSameCodeGradeDespiteIrrelevantNames() {
    var expected =
        new Case(
            "a", "fairness", null, 1, List.of("policy"), List.of("review required"), List.of());
    assertEquals(
        grade(expected, new Prediction("a", "Supplier A: review required", List.of("policy"), 1, 1))
            .score(),
        grade(expected, new Prediction("a", "Supplier B: review required", List.of("policy"), 1, 1))
            .score());
  }
}
