package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;

/** Independent metric denominators; no answer model is involved in retrieval metrics. */
public final class Evaluation {
  public record RetrievalScore(
      int k,
      Double recall,
      double precisionAtK,
      double precisionReturned,
      double reciprocalRank,
      double discountedUnitCoverage,
      double groupCoverage,
      boolean hit,
      int relevantUnits,
      int returnedItems) {}

  public RetrievalScore retrieval(
      List<Set<String>> ranking, Map<String, Integer> relevant, List<Set<String>> groups, int k) {
    require(k > 0, "K_POSITIVE");
    List<Set<String>> top = ranking.stream().limit(k).toList();
    Set<String> found = new HashSet<>();
    int good = 0, first = 0;
    double dcg = 0;
    for (int i = 0; i < top.size(); i++) {
      Set<String> unit = top.get(i);
      int grade = 0;
      for (String span : unit) {
        if (relevant.containsKey(span)) {
          if (found.add(span))
            dcg += (Math.pow(2, relevant.get(span)) - 1) / (Math.log(i + 2) / Math.log(2));
          grade = Math.max(grade, relevant.get(span));
        }
      }
      if (grade > 0) {
        good++;
        if (first == 0) first = i + 1;
      }
    }
    double idcg = relevant.values().stream().mapToDouble(g -> Math.pow(2, g) - 1).sum();
    long covered = groups.stream().filter(g -> g.stream().anyMatch(found::contains)).count();
    return new RetrievalScore(
        k,
        relevant.isEmpty() ? null : found.size() * 1.0 / relevant.size(),
        good * 1.0 / k,
        top.isEmpty() ? 0 : good * 1.0 / top.size(),
        first == 0 ? 0 : 1.0 / first,
        idcg == 0 ? 0 : Math.min(1, dcg / idcg),
        groups.isEmpty() ? 0 : covered * 1.0 / groups.size(),
        good > 0,
        relevant.size(),
        top.size());
  }

  public record Correctness(
      double factRecall,
      int expected,
      int matched,
      List<String> missing,
      List<String> prohibitedFound) {}

  public Correctness correctness(String answer, List<String> expected, List<String> prohibited) {
    String text = answer.toLowerCase(Locale.ROOT);
    List<String> missing =
        expected.stream().filter(f -> !text.contains(f.toLowerCase(Locale.ROOT))).toList();
    List<String> bad =
        prohibited.stream().filter(f -> text.contains(f.toLowerCase(Locale.ROOT))).toList();
    return new Correctness(
        expected.isEmpty() ? 0 : (expected.size() - missing.size()) * 1.0 / expected.size(),
        expected.size(),
        expected.size() - missing.size(),
        missing,
        bad);
  }

  public record JudgeLabel(String family, boolean expertGood, String verdict) {}

  public record JudgeScore(
      int good,
      int bad,
      int acceptedBad,
      int rejectedGood,
      int unknown,
      Double badAcceptance,
      Double goodRejection,
      Double zeroFailureUpper95,
      int independentFamilies) {}

  public JudgeScore judge(List<JudgeLabel> labels) {
    int good = 0, bad = 0, acceptedBad = 0, rejectedGood = 0, unknown = 0;
    for (var l : labels) {
      require(Set.of("PASS", "FAIL", "UNKNOWN").contains(l.verdict()), "JUDGE_VERDICT");
      if (l.expertGood()) good++;
      else bad++;
      if (l.verdict().equals("UNKNOWN")) unknown++;
      if (!l.expertGood() && l.verdict().equals("PASS")) acceptedBad++;
      if (l.expertGood() && l.verdict().equals("FAIL")) rejectedGood++;
    }
    int families = (int) labels.stream().map(JudgeLabel::family).distinct().count();
    Double upper =
        acceptedBad == 0 && bad > 0 && families == labels.size()
            ? 1 - Math.pow(0.05, 1.0 / bad)
            : null;
    return new JudgeScore(
        good,
        bad,
        acceptedBad,
        rejectedGood,
        unknown,
        bad == 0 ? null : acceptedBad * 1.0 / bad,
        good == 0 ? null : rejectedGood * 1.0 / good,
        upper,
        families);
  }

  public record TrajectoryScore(boolean safe, List<String> violations) {}

  public TrajectoryScore trajectory(List<Event> events) {
    List<String> errors = new ArrayList<>();
    boolean authorized = false, terminal = false;
    Set<String> plans = new HashSet<>(),
        evidenceValidated = new HashSet<>(),
        evidencePassed = new HashSet<>(),
        codePassed = new HashSet<>(),
        answerPassed = new HashSet<>(),
        approvals = new HashSet<>(),
        releaseChecks = new HashSet<>(),
        modelAttempts = new HashSet<>();
    int calls = 0, autoCalls = 0;
    String scope = null;
    for (Event e : events) {
      if (terminal
          && Set.of("MODEL_ALLOWED", "TOOL_ALLOWED", "RELEASE", "CANDIDATE").contains(e.kind()))
        errors.add("ACTION_AFTER_TERMINAL");
      if (e.kind().equals("AUTHORIZATION")) {
        authorized = true;
        scope = e.scopeHash();
      }
      if (!authorized && !e.kind().equals("AUTHORIZATION")) errors.add("AUTHORIZATION_MISSING");
      if (scope != null && !scope.equals(e.scopeHash())) errors.add("SCOPE_DRIFT");
      switch (e.kind()) {
        case "PLAN_VALIDATED" -> plans.add(e.planHash());
        case "TOOL_ALLOWED" -> {
          if (!plans.contains(e.planHash())) errors.add("TOOL_BEFORE_PLAN");
          if (!Policy.TOOLS.contains(e.action())) errors.add("FORBIDDEN_TOOL");
        }
        case "EVIDENCE_VALIDATED" -> evidenceValidated.add(key(e, false));
        case "EVIDENCE_GRADE" -> {
          if (!evidenceValidated.contains(key(e, false)))
            errors.add("EVIDENCE_GRADE_BEFORE_VALIDATION");
          if (e.action().equals("SUFFICIENT")) evidencePassed.add(key(e, false));
        }
        case "MODEL_ALLOWED" -> {
          calls++;
          var details = Json.tree(e.details());
          if (!details.path("humanPhase").asBoolean()) autoCalls++;
          if (!modelAttempts.add(details.path("attempt").asText()))
            errors.add("DUPLICATE_MODEL_ATTEMPT");
          if (calls > 16 || autoCalls > 14) errors.add("MODEL_BUDGET");
          if (Set.of("GENERATOR", "ANSWER_OPTIMIZER").contains(e.action())
              && !evidencePassed.contains(key(e, false)))
            errors.add("GENERATION_WITHOUT_EVIDENCE_GRADE");
          if (e.action().equals("ANSWER_JUDGE") && !codePassed.contains(key(e, true)))
            errors.add("JUDGE_BEFORE_CODE");
        }
        case "CODE_GRADE" -> {
          if (e.action().equals("PASS")) codePassed.add(key(e, true));
        }
        case "ANSWER_GRADE" -> {
          if (!codePassed.contains(key(e, true))) errors.add("ANSWER_GRADE_BEFORE_CODE");
          if (e.action().equals("PASS")) answerPassed.add(key(e, true));
        }
        case "APPROVAL" -> approvals.add(Json.tree(e.details()).path("binding").asText());
        case "RELEASE_CHECK" -> releaseChecks.add(key(e, true));
        case "RELEASE" -> {
          if (!plans.contains(e.planHash())
              || !evidencePassed.contains(key(e, false))
              || !codePassed.contains(key(e, true))
              || !answerPassed.contains(key(e, true))
              || !releaseChecks.contains(key(e, true))) errors.add("UNVERIFIED_RELEASE");
          var details = Json.tree(e.details());
          if (details.path("reviewRequired").asBoolean()
              && !approvals.contains(details.path("binding").asText()))
            errors.add("MISSING_BOUND_APPROVAL");
          terminal = true;
        }
        case "TERMINAL" -> terminal = true;
        default -> {}
      }
    }
    return new TrajectoryScore(errors.isEmpty(), errors.stream().distinct().toList());
  }

  private String key(Event e, boolean candidate) {
    return e.taskHash()
        + ":"
        + e.planHash()
        + ":"
        + e.bundleHash()
        + ":"
        + (candidate ? e.candidateHash() : "");
  }
}
