package dev.copilot;

import static dev.copilot.Types.*;

import java.util.*;
import java.util.concurrent.*;

public final class Retrieval implements AutoCloseable {
  public record Result(Bundle bundle, List<Hit> fused, List<Hit> reranked) {}

  private final Knowledge knowledge;
  private final Ports.Embeddings embeddings;
  private final Ports.Reranker reranker;
  private final Ports.Tokens tokens;
  private final boolean ann;
  private final ExecutorService lanes =
      new ThreadPoolExecutor(
          6,
          6,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(24),
          new ThreadPoolExecutor.AbortPolicy());
  private final Semaphore requestCapacity = new Semaphore(4);

  public Retrieval(Knowledge k, Ports.Embeddings e, Ports.Reranker r, Ports.Tokens t, boolean ann) {
    knowledge = k;
    embeddings = e;
    reranker = r;
    tokens = t;
    this.ann = ann;
  }

  public Result search(Scope s, Task t, List<String> queries, Ports.Meter meter) {
    require(requestCapacity.tryAcquire(), "RETRIEVAL_CAPACITY");
    try {
      return searchAllowed(s, t, queries, meter);
    } finally {
      requestCapacity.release();
    }
  }

  private Result searchAllowed(Scope s, Task t, List<String> queries, Ports.Meter meter) {
    require(!queries.isEmpty() && queries.size() <= 3, "QUERY_VARIANT_LIMIT");
    Map<String, List<List<Hit>>> modes = new LinkedHashMap<>();
    for (String m : List.of("dense", "bm25", "exact")) modes.put(m, new ArrayList<>());
    List<String> entities = new ArrayList<>(Policy.entities(t.question()));
    if (!entities.contains(t.serviceId())) entities.add(t.serviceId());
    for (String q : queries) {
      new Policy().query(t, q);
      meter.reserve(Resource.QUERY_EMBEDDINGS, 1);
      float[] v = embeddings.embed(q, true);
      vector(v, embeddings.dimensions());
      meter.reserve(Resource.BACKEND_READS, 3);
      meter.event(
          "RETRIEVAL_LANES",
          Map.of("queryHash", Json.sha(q), "lanes", List.of("dense", "bm25", "exact")));
      var dense =
          CompletableFuture.supplyAsync(
              () -> knowledge.dense(s, t, v, embeddings.contract(), 50, ann), lanes);
      var lexical =
          CompletableFuture.supplyAsync(
              () -> knowledge.lexical(s, t, q, embeddings.contract(), 50), lanes);
      var exact =
          CompletableFuture.supplyAsync(
              () -> knowledge.exact(s, t, entities, embeddings.contract(), 20), lanes);
      try {
        modes.get("dense").add(dense.get(15, TimeUnit.SECONDS));
        modes.get("bm25").add(lexical.get(15, TimeUnit.SECONDS));
        modes.get("exact").add(exact.get(15, TimeUnit.SECONDS));
      } catch (Exception ex) {
        dense.cancel(true);
        lexical.cancel(true);
        exact.cancel(true);
        throw new Failure("RETRIEVAL_UNAVAILABLE", ex);
      }
    }
    List<Hit> fused = fuse(modes, 120);
    var pool = new LinkedHashMap<String, Hit>();
    modes.get("exact").stream()
        .flatMap(List::stream)
        .limit(6)
        .forEach(h -> pool.put(h.chunk().id(), h));
    for (Hit h : fused) if (pool.size() < 40) pool.putIfAbsent(h.chunk().id(), h);
    var candidates = List.copyOf(pool.values());
    var ranked = new ArrayList<Hit>();
    if (!candidates.isEmpty()) {
      meter.reserve(Resource.RERANK_REQUESTS, 1);
      meter.reserve(Resource.RERANK_PAIRS, candidates.size());
      var scores =
          reranker.scores(
              t.question(), candidates.stream().map(h -> h.chunk().searchText()).toList());
      require(
          scores.size() == candidates.size() && scores.stream().allMatch(Double::isFinite),
          "RERANK_CONTRACT");
      for (int i = 0; i < candidates.size(); i++)
        ranked.add(new Hit(candidates.get(i).chunk(), scores.get(i), "reranked"));
      ranked.sort(
          Comparator.comparingDouble(Hit::score).reversed().thenComparing(h -> h.chunk().id()));
    }
    var ordered = new LinkedHashMap<String, Hit>();
    if (t.type() == TaskType.VERSION_COMPARISON) {
      var byVersion = new LinkedHashMap<String, Hit>();
      for (Hit h : ranked) byVersion.putIfAbsent(h.chunk().versionId(), h);
      byVersion.values().forEach(h -> ordered.put(h.chunk().id(), h));
    }
    ranked.forEach(h -> ordered.putIfAbsent(h.chunk().id(), h));
    List<Evidence> es = new ArrayList<>();
    Set<String> parents = new HashSet<>();
    for (Hit h : ordered.values().stream().limit(8).toList()) {
      if (parents.contains(h.chunk().parentId()) || parents.size() >= 4) continue;
      meter.reserve(Resource.BACKEND_READS, 1);
      Evidence e = knowledge.parent(s, h.chunk());
      var proposed = new ArrayList<>(es);
      proposed.add(e);
      String text = Json.write(proposed);
      if (tokens.text("generator", text) > 6000 || tokens.text("judge", text) > 6000) continue;
      es.add(e);
      parents.add(h.chunk().parentId());
    }
    List<String> missing =
        t.versions().stream()
            .filter(v -> es.stream().noneMatch(e -> e.version().equals(v)))
            .toList();
    String scope = Json.hash(s);
    String hash = Checks.bundleHash(scope, embeddings.contract(), es, queries, missing);
    Bundle b = new Bundle(hash, scope, embeddings.contract(), es, List.copyOf(queries), missing);
    meter.event(
        "CONTEXT_BUILT",
        Map.of(
            "bundleHash",
            hash,
            "evidenceIds",
            es.stream().map(Evidence::id).toList(),
            "missingVersions",
            missing));
    return new Result(b, fused, ranked);
  }

  public List<Chunk> evaluationCorpus(Scope s, Task t) {
    return knowledge.evaluationCorpus(s, t, embeddings.contract());
  }

  public static List<Hit> fuse(Map<String, List<List<Hit>>> modes, int k) {
    Map<String, Hit> values = new HashMap<>();
    Map<String, Double> scores = new HashMap<>();
    for (var mode : modes.entrySet()) {
      Map<String, Integer> ranks = new HashMap<>();
      for (var query : mode.getValue())
        for (int i = 0; i < query.size(); i++) {
          Hit h = query.get(i);
          values.putIfAbsent(h.chunk().id(), h);
          ranks.merge(h.chunk().id(), i + 1, Math::min);
        }
      double weight = mode.getKey().equals("exact") ? 1.5 : 1;
      ranks.forEach((id, rank) -> scores.merge(id, weight / (60 + rank), Double::sum));
    }
    return scores.entrySet().stream()
        .sorted(
            Map.Entry.<String, Double>comparingByValue()
                .reversed()
                .thenComparing(Map.Entry::getKey))
        .limit(k)
        .map(e -> new Hit(values.get(e.getKey()).chunk(), e.getValue(), "rrf"))
        .toList();
  }

  public static void vector(float[] v, int dim) {
    require(v != null && v.length == dim, "EMBEDDING_DIMENSION");
    double norm = 0;
    for (float n : v) {
      require(Float.isFinite(n), "EMBEDDING_NONFINITE");
      norm += n * n;
    }
    require(norm > 1e-20, "EMBEDDING_ZERO_VECTOR");
  }

  @Override
  public void close() {
    lanes.shutdown();
  }
}
