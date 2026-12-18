package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import java.util.*;

public final class CoverageGuard {
  private CoverageGuard() {}

  public static List<String> defects(List<Unit> expected, List<UnitResult> returned) {
    Map<String, Unit> manifest = new LinkedHashMap<>();
    List<String> issues = new ArrayList<>();
    for (Unit u : expected)
      if (manifest.putIfAbsent(u.id(), u) != null) issues.add("DUPLICATE_EXPECTED:" + u.id());
    Set<String> seen = new HashSet<>();
    for (UnitResult r : returned) {
      if (!seen.add(r.id())) issues.add("DUPLICATE_RESULT:" + r.id());
      Unit unit = manifest.get(r.id());
      if (unit == null) {
        issues.add("UNEXPECTED:" + r.id());
        continue;
      }
      if (!unit.version().equals(r.version())) issues.add("STALE:" + r.id());
      if (!r.status().equals("COMPLETED")) issues.add("FAILED:" + r.id());
      if (r.answer() == null
          || r.answer().evidenceIds() == null
          || !r.answer().evidenceIds().contains(evidenceId(unit)))
        issues.add("UNSUPPORTED:" + r.id());
    }
    for (String id : manifest.keySet()) if (!seen.contains(id)) issues.add("MISSING:" + id);
    return List.copyOf(issues);
  }

  public static String evidenceId(Unit unit) {
    return "section:" + unit.id() + ":" + unit.version();
  }
}
