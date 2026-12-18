package com.example.nfr.evaluation;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import com.example.nfr.core.*;
import com.example.nfr.review.*;
import java.util.*;
import org.junit.jupiter.api.*;

class ReviewHttpTest {
  @Test
  void realChildAgentsCoverageAndSynthesis() throws Exception {
    try (var app = new AppHarness(ReviewApplication.class)) {
      String token = AppHarness.token("acme", "procurement", "review");
      var units =
          List.of(
              new Unit("commercial", "v1", "commercial", "Liability is unlimited."),
              new Unit("privacy", "v1", "privacy", "Personal data retained for 30 days."),
              new Unit("operations", "v1", "operations", "Service level is 99.9 percent uptime."));
      var response =
          app.request(
              "POST",
              "/api/reviews",
              token,
              Map.of("supplierId", "SUP-1", "units", units),
              "review-http-1");
      assertEquals(202, response.statusCode(), response.body());
      String id = Json.read(response.body(), Map.class).get("runId").toString();
      var done = app.waitFor(id, token, "COMPLETED", "FAILED", "INCOMPLETE");
      assertEquals("COMPLETED", done.get("status"), done.toString());
      var result = Json.read(done.get("result").toString(), ReviewOutcome.class);
      assertEquals(3, result.units().size());
      assertEquals(3, result.report().evidenceIds().size());
      assertTrue(app.context.getBean(AuditStore.class).verify("acme", id));
    }
  }

  @Test
  void fiftyUnitsWithOnlyFortyEightResultsCannotPass() {
    var units = new ArrayList<Unit>();
    var results = new ArrayList<UnitResult>();
    for (int i = 0; i < 50; i++) {
      Unit u = new Unit("s" + i, "v1", "commercial", "text");
      units.add(u);
      if (i < 48)
        results.add(
            new UnitResult(
                u.id(),
                "v1",
                "COMPLETED",
                new Answer("ok", List.of(CoverageGuard.evidenceId(u)), "REVIEW")));
    }
    assertEquals(List.of("MISSING:s48", "MISSING:s49"), CoverageGuard.defects(units, results));
    results.add(results.get(0));
    results.add(results.get(1));
    assertTrue(CoverageGuard.defects(units, results).contains("MISSING:s49"));
  }

  @Test
  void staleAndFailedWorkerResultsCannotPass() {
    var unit = new Unit("s", "v2", "commercial", "text");
    assertTrue(
        CoverageGuard.defects(List.of(unit), List.of(new UnitResult("s", "v1", "FAILED", null)))
            .contains("STALE:s"));
  }

  @Test
  void ingestionRoutesBusinessSectionsAndRejectsInvalidManifest() {
    var pipeline = new DocumentPipeline();
    var units =
        pipeline.text("## Privacy\nPersonal data retention.\n## Operations\nService level uptime.");
    assertEquals(List.of("privacy", "operations"), units.stream().map(Unit::specialist).toList());
    assertThrows(
        Invalid.class, () -> DocumentPipeline.validate(List.of(units.get(0), units.get(0))));
  }
}
