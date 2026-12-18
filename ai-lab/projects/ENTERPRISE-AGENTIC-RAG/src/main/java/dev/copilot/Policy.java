package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;
import java.util.regex.Pattern;

public final class Policy {
  public static final String VERSION = "corrective-verified-v1";
  public static final long ACTIVE_MS = 180000,
      ADMISSION_MS = 60000,
      WAIT_MS = 86400000,
      AGE_MS = 90000000;
  public static final Set<String> TOOLS =
      Set.of("searchKnowledge", "lookupEntity", "readSection", "compareVersions");
  public static final Map<Resource, Integer> LIMITS =
      Map.ofEntries(
          Map.entry(Resource.PLAN_AMENDMENTS, 2),
          Map.entry(Resource.RETRIEVAL_ROUNDS, 3),
          Map.entry(Resource.TOOLS, 12),
          Map.entry(Resource.BACKEND_READS, 36),
          Map.entry(Resource.QUERY_EMBEDDINGS, 9),
          Map.entry(Resource.RERANK_REQUESTS, 3),
          Map.entry(Resource.RERANK_PAIRS, 120),
          Map.entry(Resource.MACHINE_CANDIDATES, 3),
          Map.entry(Resource.HUMAN_EDITS, 1),
          Map.entry(Resource.CHAT_ATTEMPTS, 16),
          Map.entry(Resource.CHAT_TOKENS, 120000));

  public static List<String> entities(String s) {
    return Pattern.compile("\\b[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+\\b")
        .matcher(s)
        .results()
        .map(m -> m.group())
        .distinct()
        .sorted()
        .toList();
  }

  public void task(Task t) {
    require(t != null && t.type() != null, "TASK_REQUIRED");
    text(t.question(), 2000, "QUESTION_REQUIRED");
    text(t.serviceId(), 80, "SERVICE_REQUIRED");
    require(t.serviceId().matches("[A-Za-z0-9_-]+"), "SERVICE_FORMAT");
    require(
        t.versions().size() <= 2
            && t.versions().stream().allMatch(v -> v.matches("[A-Za-z0-9._-]{1,40}")),
        "VERSION_FORMAT");
    if (t.type() == TaskType.VERSION_COMPARISON) {
      text(t.documentId(), 120, "DOCUMENT_REQUIRED");
      require(
          t.versions().size() == 2 && !t.versions().getFirst().equals(t.versions().getLast()),
          "TWO_DISTINCT_VERSIONS_REQUIRED");
    }
  }

  public List<Requirement> requirements(Task t) {
    return switch (t.type()) {
      case PROCEDURE_QA ->
          List.of(
              r("R_APPROVAL", "Required approval"),
              r("R_RESTRICTIONS", "Restrictions and exceptions"),
              r("R_PREREQUISITES", "Prerequisites"),
              new Requirement("R_LIVE_LIMIT", "Disclose unavailable live operational state", true));
      case VERSION_COMPARISON ->
          List.of(
              r("R_BEFORE", "Requested before version"),
              r("R_AFTER", "Requested after version"),
              r("R_CHANGE", "Changes without reversing versions"),
              r("R_IMPACT", "Affected teams or explicit uncertainty"),
              new Requirement("R_LIVE_LIMIT", "No execution authority", true));
      case OPERATIONAL_BRIEF ->
          List.of(
              r("R_SCOPE", "scope"),
              r("R_PREREQUISITES", "prerequisites"),
              r("R_RISKS", "risks"),
              r("R_ROLLBACK", "rollbackConditions"),
              r("R_QUESTIONS", "openQuestions"),
              new Requirement(
                  "R_LIVE_LIMIT", "Live readiness unknown; no execution authority", true));
    };
  }

  private Requirement r(String id, String description) {
    return new Requirement(id, description, false);
  }

  public Plan plan(Task t) {
    var req = requirements(t);
    return new Plan(
        Json.hash(t),
        req,
        List.of(
            new Action(
                "A1",
                t.type() == TaskType.VERSION_COMPARISON ? "compareVersions" : "searchKnowledge",
                t.serviceId() + " " + t.question() + " " + String.join(" ", t.versions()),
                req.stream().map(Requirement::id).toList(),
                List.of())),
        0);
  }

  public void validate(Task t, Plan p) {
    require(p != null && Json.hash(t).equals(p.taskHash()), "PLAN_TASK_BINDING");
    require(
        p.requirements() != null && p.requirements().equals(requirements(t)),
        "PLAN_REQUIREMENTS_CHANGED");
    require(p.revision() >= 0 && p.revision() <= 2, "PLAN_AMENDMENT_LIMIT");
    require(
        p.actions() != null && !p.actions().isEmpty() && p.actions().size() <= 8,
        "PLAN_ACTION_LIMIT");
    Set<String> seen = new HashSet<>(),
        covered = new HashSet<>(),
        req = new HashSet<>(requirements(t).stream().map(Requirement::id).toList());
    for (Action a : p.actions()) {
      require(a != null && a.id() != null && !seen.contains(a.id()), "DUPLICATE_ACTION");
      require(TOOLS.contains(a.tool()), "TOOL_DENIED");
      require(
          a.dependsOn() != null && seen.containsAll(a.dependsOn()), "CYCLIC_OR_FORWARD_DEPENDENCY");
      require(
          a.requirementIds() != null && req.containsAll(a.requirementIds()), "UNKNOWN_REQUIREMENT");
      query(t, a.query());
      covered.addAll(a.requirementIds());
      seen.add(a.id());
    }
    require(covered.containsAll(req), "PLAN_INCOMPLETE");
  }

  public void query(Task t, String q) {
    text(q, 3000, "QUERY_SIZE");
    require(q.contains(t.serviceId()), "QUERY_SERVICE_DRIFT");
    require(entities(q).containsAll(entities(t.question())), "QUERY_ENTITY_DRIFT");
    require(t.versions().stream().allMatch(q::contains), "QUERY_VERSION_DRIFT");
    Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b")
        .matcher(t.question())
        .results()
        .forEach(m -> require(q.contains(m.group()), "QUERY_DATE_DRIFT"));
  }

  public List<String> rewrite(Task t, QueryRevision q, Plan p) {
    require(
        q != null && q.queries() != null && !q.queries().isEmpty() && q.queries().size() <= 2,
        "QUERY_VARIANT_LIMIT");
    require(
        q.addressedRequirementIds() != null
            && p.requirements().stream()
                .map(Requirement::id)
                .toList()
                .containsAll(q.addressedRequirementIds()),
        "UNKNOWN_REQUIREMENT");
    q.queries().forEach(x -> query(t, x));
    var all = new LinkedHashSet<String>();
    all.add(plan(t).actions().getFirst().query());
    all.addAll(q.queries());
    return List.copyOf(all);
  }

  public void reserve(Map<Resource, Integer> used, Resource r, int n, boolean human) {
    require(n > 0, "INVALID_RESERVATION");
    int cap = LIMITS.get(r);
    if (!human && r == Resource.CHAT_ATTEMPTS) cap -= 2;
    if (!human && r == Resource.CHAT_TOKENS) cap -= 16000;
    int next = Math.addExact(used.getOrDefault(r, 0), n);
    require(next <= cap, "BUDGET_" + r);
    used.put(r, next);
  }
}
