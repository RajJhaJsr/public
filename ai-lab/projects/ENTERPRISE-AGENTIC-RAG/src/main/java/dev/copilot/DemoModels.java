package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;

/** Deterministic, deliberately labelled fixtures. Never evidence of real LLM quality. */
public final class DemoModels
    implements Ports.Chat, Ports.Embeddings, Ports.Reranker, Ports.Tokens {
  @Override
  public String mode() {
    return "FIXTURE_NOT_LIVE_LLM";
  }

  @Override
  public String identity(Role r) {
    return "fixture-" + r + "-v1";
  }

  @Override
  public String identity() {
    return "fixture-word-counter-and-ranker-v1";
  }

  @Override
  public int text(String role, String s) {
    return Math.max(1, (s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 2) / 3);
  }

  @Override
  public int prompt(Role r, String system, String user) {
    return text("fixture", system) + text("fixture", user) + 32;
  }

  @Override
  public int dimensions() {
    return 64;
  }

  @Override
  public String contract() {
    return "fixture-hash-64-v1";
  }

  @Override
  public float[] embed(String s, boolean q) {
    float[] v = new float[64];
    for (String w : Knowledge.terms(s)) v[Math.floorMod(w.hashCode(), 64)] += 1;
    Retrieval.vector(v, 64);
    return v;
  }

  @Override
  public List<Double> scores(String q, List<String> passages) {
    Set<String> terms = new HashSet<>(Knowledge.terms(q));
    return passages.stream()
        .map(p -> Knowledge.terms(p).stream().filter(terms::contains).distinct().count() * 1.0)
        .toList();
  }

  @Override
  public ModelReply call(Role role, String system, String user, int limit, long timeout) {
    var n = Json.tree(user);
    Task task = Json.read(n.path("task").toString(), Task.class);
    Plan plan =
        n.hasNonNull("plan")
            ? Json.read(n.path("plan").toString(), Plan.class)
            : new Policy().plan(task);
    Bundle b = n.hasNonNull("bundle") ? Json.read(n.path("bundle").toString(), Bundle.class) : null;
    Object result =
        switch (role) {
          case PLANNER -> new Policy().plan(task);
          case QUERY_REWRITER ->
              new QueryRevision(
                  List.of(
                      new Policy().plan(task).actions().getFirst().query()
                          + " approval settlement paused consumption prerequisites restrictions"
                          + " rollback risks teams"),
                  plan.requirements().stream()
                      .filter(r -> !r.disclosure())
                      .map(Requirement::id)
                      .toList());
          case EVIDENCE_JUDGE -> grade(plan, b);
          case GENERATOR, ANSWER_OPTIMIZER -> draft(task, plan, b);
          case ANSWER_JUDGE ->
              judge(task, plan, b, Json.read(n.path("candidate").toString(), Candidate.class));
        };
    String json = Json.write(result);
    return new ModelReply(json, null, null, identity(role), false);
  }

  private List<RequirementResult> supports(Plan p, Bundle b) {
    return p.requirements().stream()
        .map(
            r ->
                new RequirementResult(
                    r.id(),
                    r.disclosure()
                        ? Support.REQUIRES_DISCLOSURE
                        : b.evidence().isEmpty() ? Support.MISSING : Support.SUPPORTED,
                    r.disclosure()
                        ? List.<String>of()
                        : b.evidence().stream().map(Evidence::id).toList()))
        .toList();
  }

  private EvidenceGrade grade(Plan p, Bundle b) {
    boolean ok = !b.evidence().isEmpty() && b.missingVersions().isEmpty();
    return new EvidenceGrade(
        ok ? EvidenceVerdict.SUFFICIENT : EvidenceVerdict.INSUFFICIENT,
        supports(p, b),
        ok
            ? List.of()
            : List.of(
                new Finding(
                    "MISSING_EVIDENCE",
                    Severity.MATERIAL,
                    List.of(),
                    p.requirements().stream()
                        .filter(r -> !r.disclosure())
                        .map(Requirement::id)
                        .toList(),
                    List.of(),
                    "The fixture has no complete evidence bundle.",
                    Repair.QUERY_REWRITE)));
  }

  private Draft draft(Task t, Plan p, Bundle b) {
    List<Claim> claims = new ArrayList<>();
    int i = 1;
    for (Requirement r : p.requirements()) {
      if (r.disclosure()) continue;
      Evidence e = b.evidence().get((i - 1) % b.evidence().size());
      String section = t.type() == TaskType.OPERATIONAL_BRIEF ? r.description() : r.id();
      String sentence = sentence(e.text(), r.id());
      claims.add(new Claim("C" + (i++), sentence, section, List.of(e.id()), List.of(r.id())));
    }
    return new Draft(
        AnswerStatus.ANSWERED,
        claims,
        List.of(Limitation.LIVE_STATE_UNAVAILABLE, Limitation.NO_EXECUTION_AUTHORITY));
  }

  private String sentence(String text, String requirement) {
    String marker =
        switch (requirement) {
          case "R_APPROVAL" -> "approval";
          case "R_RESTRICTIONS" -> "settlement";
          case "R_PREREQUISITES" -> "paused";
          case "R_RISKS" -> "risk";
          case "R_ROLLBACK" -> "rollback";
          case "R_QUESTIONS" -> "verify";
          case "R_IMPACT" -> "team";
          default -> "";
        };
    var sentences =
        Arrays.stream(text.split("(?<=[.!?])\\s+|\\n+")).filter(s -> !s.isBlank()).toList();
    return sentences.stream()
        .filter(s -> s.toLowerCase(Locale.ROOT).contains(marker))
        .findFirst()
        .orElse(sentences.getFirst());
  }

  private AnswerGrade judge(Task t, Plan p, Bundle b, Candidate c) {
    boolean valid = new Checks().draft(t, p, b, c.draft()).pass();
    var cg =
        c.draft().claims().stream()
            .map(
                cl ->
                    new ClaimGrade(
                        cl.id(),
                        b.evidence().stream()
                                .filter(e -> cl.evidenceIds().contains(e.id()))
                                .anyMatch(e -> e.text().contains(cl.text()))
                            ? Outcome.PASS
                            : Outcome.FAIL,
                        cl.evidenceIds()))
            .toList();
    boolean pass = valid && cg.stream().allMatch(x -> x.outcome() == Outcome.PASS);
    var criteria =
        Checks.CRITERIA.stream()
            .sorted()
            .map(id -> new Criterion(id, pass ? Outcome.PASS : Outcome.FAIL, pass ? 3 : 0))
            .toList();
    return new AnswerGrade(
        pass ? Verdict.PASS : Verdict.REVISE,
        criteria,
        cg,
        supports(p, b),
        pass
            ? List.of()
            : List.of(
                new Finding(
                    "FIXTURE_UNSUPPORTED_TEXT",
                    Severity.MATERIAL,
                    c.draft().claims().stream().map(Claim::id).toList(),
                    List.of(),
                    List.of(),
                    "Use exact source text in fixture mode.",
                    Repair.ANSWER_REWRITE)));
  }
}
