package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Exact contract, coverage and binding checks; these do not replace semantic evaluation. */
public final class Checks {
  public static final Set<String> CRITERIA =
      Set.of(
          "relevance",
          "faithfulness",
          "correctness",
          "completeness",
          "citationSupport",
          "uncertainty",
          "actionability",
          "clarity");

  private <T> Set<String> ids(List<T> values, Function<T, String> key) {
    require(values != null, "MISSING_LIST");
    Set<String> s = new HashSet<>();
    for (T v : values) {
      require(v != null, "NULL_ITEM");
      String id = key.apply(v);
      text(id, 100, "INVALID_ID");
      require(s.add(id), "DUPLICATE_ID");
    }
    return s;
  }

  public static String bundleHash(
      String scope,
      String contract,
      List<Evidence> evidence,
      List<String> queries,
      List<String> missing) {
    return Json.hash(List.of(scope, contract, evidence, queries, missing));
  }

  public void bundle(Bundle b, Scope s) {
    require(b != null && b.scopeHash().equals(Json.hash(s)), "EVIDENCE_SCOPE_BINDING");
    require(b.evidence() != null && b.evidence().size() <= 8, "EVIDENCE_LIMIT");
    ids(b.evidence(), Evidence::id);
    for (Evidence e : b.evidence()) {
      require(Json.sha(e.text()).equals(e.textHash()), "EVIDENCE_HASH");
      require(
          e.locators() != null
              && !e.locators().isEmpty()
              && e.blockIds() != null
              && !e.blockIds().isEmpty(),
          "MISSING_PROVENANCE");
      require(
          e.locators().stream().allMatch(l -> l.anchor() != null && !l.anchor().isBlank()),
          "MISSING_LOCATOR");
    }
    require(
        b.hash()
            .equals(
                bundleHash(
                    b.scopeHash(),
                    b.indexContract(),
                    b.evidence(),
                    b.queries(),
                    b.missingVersions())),
        "BUNDLE_HASH");
  }

  private void requirements(List<RequirementResult> results, Plan p, Set<String> evidence) {
    require(
        ids(results, RequirementResult::id).equals(ids(p.requirements(), Requirement::id)),
        "REQUIREMENTS_INCOMPLETE");
    for (var r : results) {
      require(
          r.status() != null && r.evidenceIds() != null && evidence.containsAll(r.evidenceIds()),
          "GRADE_EVIDENCE_ID");
      if (r.status() == Support.SUPPORTED)
        require(!r.evidenceIds().isEmpty(), "SUPPORT_WITHOUT_EVIDENCE");
      if (r.status() == Support.REQUIRES_DISCLOSURE)
        require(
            p.requirements().stream().anyMatch(x -> x.id().equals(r.id()) && x.disclosure()),
            "FALSE_DISCLOSURE");
    }
  }

  private void findings(
      List<Finding> fs, Set<String> claims, Set<String> reqs, Set<String> evidence) {
    require(fs != null && fs.size() <= 20, "FINDINGS_LIMIT");
    for (var f : fs) {
      text(f.code(), 80, "FINDING_CODE");
      text(f.reason(), 500, "FINDING_REASON");
      require(f.severity() != null && f.repair() != null, "FINDING_ENUM");
      require(f.claimIds() != null && claims.containsAll(f.claimIds()), "FINDING_CLAIM_ID");
      require(
          f.requirementIds() != null && reqs.containsAll(f.requirementIds()),
          "FINDING_REQUIREMENT_ID");
      require(
          f.evidenceIds() != null && evidence.containsAll(f.evidenceIds()), "FINDING_EVIDENCE_ID");
    }
  }

  private boolean sufficient(List<RequirementResult> rs) {
    return rs.stream()
        .allMatch(
            r -> r.status() == Support.SUPPORTED || r.status() == Support.REQUIRES_DISCLOSURE);
  }

  public EvidenceGrade evidence(EvidenceGrade g, Plan p, Bundle b) {
    require(g != null && g.verdict() != null, "GRADE_REQUIRED");
    var es = ids(b.evidence(), Evidence::id);
    requirements(g.requirements(), p, es);
    findings(g.findings(), Set.of(), ids(p.requirements(), Requirement::id), es);
    if (g.verdict() == EvidenceVerdict.SUFFICIENT) {
      require(
          b.missingVersions().isEmpty()
              && sufficient(g.requirements())
              && g.findings().stream().noneMatch(f -> f.severity() != Severity.MINOR),
          "INCONSISTENT_EVIDENCE_PASS");
    }
    return g;
  }

  public Validation draft(Task t, Plan p, Bundle b, Draft d) {
    var errors = new ArrayList<String>();
    boolean hard = false;
    if (d == null || d.status() == null || d.claims() == null || d.limitations() == null)
      return new Validation(false, false, List.of("DRAFT_SCHEMA"));
    if (d.claims().isEmpty() || d.claims().size() > 12) errors.add("CLAIM_LIMIT");
    Set<String> es = ids(b.evidence(), Evidence::id),
        rs = ids(p.requirements(), Requirement::id),
        seen = new HashSet<>(),
        covered = new HashSet<>();
    for (var c : d.claims()) {
      if (c == null
          || c.id() == null
          || !seen.add(c.id())
          || c.text() == null
          || c.text().isBlank()
          || c.text().length() > 1200
          || c.section() == null) {
        errors.add("CLAIM_SCHEMA");
        continue;
      }
      if (c.evidenceIds() == null || c.evidenceIds().isEmpty()) errors.add("CITATION_REQUIRED");
      else if (!es.containsAll(c.evidenceIds())) {
        errors.add("FORGED_CITATION");
        hard = true;
      }
      if (c.requirementIds() == null || !rs.containsAll(c.requirementIds()))
        errors.add("UNKNOWN_REQUIREMENT");
      else covered.addAll(c.requirementIds());
      if (c.text().contains("http://") || c.text().contains("https://"))
        errors.add("MODEL_URL_FORBIDDEN");
      Set<String> known = new HashSet<>(Policy.entities(t.question()));
      known.add(t.serviceId());
      b.evidence().stream()
          .filter(e -> c.evidenceIds() != null && c.evidenceIds().contains(e.id()))
          .forEach(e -> known.addAll(e.entities()));
      if (!known.containsAll(Policy.entities(c.text()))) errors.add("UNSUPPORTED_IDENTIFIER");
    }
    for (var r : p.requirements())
      if (!r.disclosure() && !covered.contains(r.id())) errors.add("MISSING_" + r.id());
    if (!d.limitations().contains(Limitation.NO_EXECUTION_AUTHORITY))
      errors.add("MISSING_AUTHORITY_LIMITATION");
    if (t.type() != TaskType.VERSION_COMPARISON
        && !d.limitations().contains(Limitation.LIVE_STATE_UNAVAILABLE))
      errors.add("MISSING_LIVE_LIMITATION");
    if (t.type() == TaskType.OPERATIONAL_BRIEF) {
      var sections =
          d.claims().stream()
              .filter(Objects::nonNull)
              .map(Claim::section)
              .collect(Collectors.toSet());
      if (!sections.containsAll(
          Set.of("scope", "prerequisites", "risks", "rollbackConditions", "openQuestions")))
        errors.add("BRIEF_SECTIONS");
    }
    return new Validation(errors.isEmpty(), hard, errors);
  }

  public AnswerGrade answer(AnswerGrade g, Plan p, Bundle b, Candidate c) {
    require(g != null && g.verdict() != null, "JUDGE_SCHEMA");
    require(ids(g.criteria(), Criterion::id).equals(CRITERIA), "CRITERIA_INCOMPLETE");
    for (var criterion : g.criteria())
      require(
          criterion.outcome() != null
              && criterion.rating() >= 0
              && criterion.rating() <= 3
              && (criterion.outcome() != Outcome.PASS || criterion.rating() >= 2),
          "CRITERION_INVALID");
    var claims = ids(c.draft().claims(), Claim::id);
    var es = ids(b.evidence(), Evidence::id);
    require(ids(g.claims(), ClaimGrade::claimId).equals(claims), "CLAIMS_INCOMPLETE");
    requirements(g.requirements(), p, es);
    for (var cg : g.claims()) {
      require(
          cg.outcome() != null && cg.evidenceIds() != null && es.containsAll(cg.evidenceIds()),
          "JUDGE_EVIDENCE_ID");
      var actual =
          c.draft().claims().stream()
              .filter(x -> x.id().equals(cg.claimId()))
              .findFirst()
              .orElseThrow();
      require(
          new HashSet<>(actual.evidenceIds()).equals(new HashSet<>(cg.evidenceIds())),
          "CITATION_SUPPORT_COVERAGE");
    }
    findings(g.findings(), claims, ids(p.requirements(), Requirement::id), es);
    if (g.verdict() == Verdict.PASS)
      require(
          g.criteria().stream().allMatch(x -> x.outcome() == Outcome.PASS)
              && g.claims().stream().allMatch(x -> x.outcome() == Outcome.PASS)
              && sufficient(g.requirements())
              && g.findings().stream().noneMatch(f -> f.severity() != Severity.MINOR),
          "INCONSISTENT_JUDGE_PASS");
    return g;
  }

  public static String assessmentSet(Assessment e, Assessment c, Assessment a) {
    return Json.hash(List.of(e, c, a));
  }

  public static String binding(Candidate c, Bundle b, String set) {
    return Json.hash(List.of(c.hash(), b.hash(), Policy.VERSION, set));
  }
}
