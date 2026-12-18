package dev.copilot;

import static dev.copilot.Types.*;

import java.time.Clock;
import java.util.*;

public final class Knowledge {
  private final Db db, writer;
  private final Access access;
  private final Clock clock;

  public Knowledge(Db db, Db writer, Access access, Clock clock) {
    this.db = db;
    this.writer = writer;
    this.access = access;
    this.clock = clock;
  }

  public String documentId(String tenant, String source) {
    return Json.hash(List.of(tenant, source));
  }

  public String versionId(String tenant, IngestRequest r, String sourceHash, String contract) {
    return Json.hash(
        List.of(tenant, r.sourceId(), r.version(), sourceHash, contract, "structure-v1"));
  }

  public void stage(
      Actor a,
      IngestRequest r,
      Parsed p,
      Chunker.Result chunks,
      Map<String, float[]> vectors,
      String contract,
      String vid) {
    writer.scoped(
        new Scope(a.tenant(), a.principal(), 0, clock.millis()),
        () -> {
          writer.jdbc.queryForObject(
              "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, a.tenant());
          String did = documentId(a.tenant(), r.sourceId());
          if (writer.jdbc.queryForObject(
                  "SELECT count(*) FROM document WHERE id=?", Integer.class, did)
              == 0)
            writer.jdbc.update(
                "INSERT INTO document(id,tenant,logical_id,title,service_id) VALUES (?,?,?,?,?)",
                did,
                a.tenant(),
                r.sourceId(),
                r.title(),
                r.serviceId());
          var existing =
              writer.jdbc.queryForList(
                  "SELECT id FROM document_version WHERE document_id=? AND version_label=?",
                  String.class,
                  did,
                  r.version());
          if (!existing.isEmpty()) {
            require(vid.equals(existing.getFirst()), "VERSION_IMMUTABLE_CONFLICT");
            return null;
          }
          writer.jdbc.update(
              "INSERT INTO document_version VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
              vid,
              did,
              a.tenant(),
              r.version(),
              p.sourceHash(),
              p.parser() + ":" + p.version(),
              contract,
              "STAGED",
              r.effectiveAt(),
              null,
              clock.millis(),
              Json.write(p));
          for (Chunk c : chunks.parents()) insert(a.tenant(), did, c, "PARENT", null, contract);
          for (Chunk c : chunks.children()) {
            require(vectors.containsKey(c.id()), "EMBEDDING_MISSING");
            insert(a.tenant(), did, c, "CHILD", vectors.get(c.id()), contract);
            for (String entity : c.entities())
              writer.jdbc.update(
                  "INSERT INTO entity_reference VALUES (?,?,?)", a.tenant(), entity, c.id());
          }
          return null;
        });
  }

  private void insert(
      String tenant, String did, Chunk c, String kind, float[] vector, String contract) {
    writer.jdbc.update(
        "INSERT INTO"
            + " chunk(id,tenant,document_id,version_id,parent_id,kind,section_path,search_text,body,embedding_json,embedding_contract)"
            + " VALUES (?,?,?,?,?,?,?,?,?,?,?)",
        c.id(),
        tenant,
        did,
        c.versionId(),
        c.parentId(),
        kind,
        c.section(),
        c.searchText(),
        Json.write(c),
        vector == null ? null : Json.write(vector),
        contract);
    if (writer.postgres && vector != null)
      writer.jdbc.update(
          "UPDATE chunk SET embedding=CAST(? AS vector) WHERE id=?", Json.write(vector), c.id());
  }

  public void activate(Actor a, IngestRequest r, String vid) {
    require(a.has("INGEST") && a.has("APPROVER") && r.approved(), "SOURCE_APPROVAL_REQUIRED");
    require(r.effectiveAt() <= clock.millis(), "FUTURE_ACTIVATION_NOT_DUE");
    writer.scoped(
        new Scope(a.tenant(), a.principal(), 0, clock.millis()),
        () -> {
          writer.jdbc.queryForObject(
              "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, a.tenant());
          String did = documentId(a.tenant(), r.sourceId());
          String state =
              writer.jdbc.queryForObject(
                  "SELECT state FROM document_version WHERE id=? AND tenant=?",
                  String.class,
                  vid,
                  a.tenant());
          if ("ACTIVE".equals(state)) return null;
          require("STAGED".equals(state), "INVALID_ACTIVATION_STATE");
          require(
              writer.jdbc.queryForObject(
                      "SELECT count(*) FROM chunk WHERE version_id=? AND kind='CHILD' AND"
                          + " embedding_json IS NOT NULL",
                      Integer.class,
                      vid)
                  > 0,
              "INDEX_NOT_READY");
          require(
              r.readers() != null && !r.readers().isEmpty() && r.readers().size() <= 100,
              "READERS_REQUIRED");
          for (String reader : r.readers()) access.enabled(a.tenant(), reader);
          writer.jdbc.update("DELETE FROM document_acl WHERE document_id=?", did);
          for (String reader : new HashSet<>(r.readers()))
            writer.jdbc.update("INSERT INTO document_acl VALUES (?,?,?)", did, a.tenant(), reader);
          writer.jdbc.update(
              "UPDATE document_version SET state='SUPERSEDED' WHERE document_id=? AND"
                  + " state='ACTIVE'",
              did);
          writer.jdbc.update(
              "UPDATE document_version SET state='ACTIVE',activated_at=? WHERE id=?",
              clock.millis(),
              vid);
          writer.jdbc.update(
              "UPDATE document SET current_version=?,title=?,service_id=? WHERE id=?",
              vid,
              r.title(),
              r.serviceId(),
              did);
          writer.jdbc.update(
              "UPDATE tenant_policy SET epoch=epoch+1,corpus_epoch=corpus_epoch+1 WHERE tenant=?",
              a.tenant());
          return null;
        });
  }

  private record Filter(String sql, List<Object> args) {}

  private Filter filter(Scope s, Task t, String contract) {
    var args =
        new ArrayList<Object>(
            List.of(
                s.tenant(),
                s.principal(),
                s.snapshotAt(),
                s.snapshotAt(),
                t.serviceId(),
                contract));
    String where =
        " FROM chunk c JOIN document d ON d.id=c.document_id AND d.tenant=c.tenant JOIN"
            + " document_version v ON v.id=c.version_id AND v.tenant=c.tenant WHERE c.tenant=? AND"
            + " c.kind='CHILD' AND EXISTS (SELECT 1 FROM document_acl a WHERE a.document_id=d.id"
            + " AND a.tenant=c.tenant AND a.principal=?) AND v.state IN ('ACTIVE','SUPERSEDED') AND"
            + " v.activated_at<=? AND v.effective_at<=? AND d.service_id=? AND"
            + " c.embedding_contract=?";
    if (t.documentId() != null && !t.documentId().isBlank()) {
      where += " AND d.logical_id=?";
      args.add(t.documentId());
    }
    if (t.versions().isEmpty()) where += " AND d.current_version=v.id";
    else {
      where +=
          " AND v.version_label IN ("
              + String.join(",", Collections.nCopies(t.versions().size(), "?"))
              + ")";
      args.addAll(t.versions());
    }
    return new Filter(where, args);
  }

  public List<Chunk> evaluationCorpus(Scope s, Task t, String contract) {
    access.current(s);
    var f = filter(s, t, contract);
    var rows =
        db.scoped(
            s,
            () ->
                db.jdbc.query(
                    "SELECT c.body" + f.sql() + " ORDER BY c.id LIMIT 10001",
                    (rs, i) -> Json.read(rs.getString(1), Chunk.class),
                    f.args().toArray()));
    require(rows.size() <= 10000, "EVALUATION_CORPUS_LIMIT");
    return rows;
  }

  public List<Hit> dense(Scope s, Task t, float[] vector, String contract, int k, boolean ann) {
    access.current(s);
    var f = filter(s, t, contract);
    if (db.postgres)
      return db.scoped(
          s,
          () -> {
            if (ann) {
              db.jdbc.execute("SET LOCAL hnsw.iterative_scan='strict_order'");
              db.jdbc.execute("SET LOCAL hnsw.ef_search=100");
            } else db.jdbc.execute("SET LOCAL enable_indexscan=off");
            var args = new ArrayList<Object>();
            args.add(Json.write(vector));
            args.addAll(f.args());
            args.add(k);
            return db.jdbc.query(
                "SELECT c.body,(c.embedding <=> CAST(? AS vector)) AS distance"
                    + f.sql()
                    + " ORDER BY distance,c.id LIMIT ?",
                (rs, i) ->
                    new Hit(Json.read(rs.getString(1), Chunk.class), 1 - rs.getDouble(2), "dense"),
                args.toArray());
          });
    var rows =
        db.scoped(
            s,
            () ->
                db.jdbc.query(
                    "SELECT c.body,c.embedding_json" + f.sql() + " LIMIT 10001",
                    (rs, i) ->
                        new Hit(
                            Json.read(rs.getString(1), Chunk.class),
                            cosine(vector, Json.read(rs.getString(2), float[].class)),
                            "dense-demo"),
                    f.args().toArray()));
    require(rows.size() <= 10000, "DEMO_CORPUS_LIMIT");
    return rank(rows, k);
  }

  public List<Hit> lexical(Scope s, Task t, String query, String contract, int k) {
    access.current(s);
    var f = filter(s, t, contract);
    if (db.postgres)
      return db.scoped(
          s,
          () -> {
            var args = new ArrayList<>(f.args());
            args.add(query);
            args.add(k);
            return db.jdbc.query(
                "SELECT c.body,pdb.score(c.id) AS score"
                    + f.sql()
                    + " AND c.search_text ||| ? ORDER BY score DESC,c.id LIMIT ?",
                (rs, i) ->
                    new Hit(Json.read(rs.getString(1), Chunk.class), rs.getDouble(2), "bm25"),
                args.toArray());
          });
    var chunks =
        db.scoped(
            s,
            () ->
                db.jdbc.query(
                    "SELECT c.body" + f.sql() + " LIMIT 10001",
                    (rs, i) -> Json.read(rs.getString(1), Chunk.class),
                    f.args().toArray()));
    require(chunks.size() <= 10000, "DEMO_CORPUS_LIMIT");
    return bm25(chunks, query, k);
  }

  public List<Hit> exact(Scope s, Task t, List<String> entities, String contract, int k) {
    if (entities.isEmpty()) return List.of();
    access.current(s);
    var f = filter(s, t, contract);
    var args = new ArrayList<>(f.args());
    args.addAll(entities);
    args.add(k);
    String sql =
        "SELECT DISTINCT c.id,c.body"
            + f.sql()
            + " AND EXISTS (SELECT 1 FROM entity_reference er WHERE er.chunk_id=c.id AND"
            + " er.tenant=c.tenant AND er.exact_value IN ("
            + String.join(",", Collections.nCopies(entities.size(), "?"))
            + ")) ORDER BY c.id LIMIT ?";
    return db.scoped(
        s,
        () ->
            db.jdbc.query(
                sql,
                (rs, i) -> new Hit(Json.read(rs.getString(2), Chunk.class), 1, "exact"),
                args.toArray()));
  }

  public Evidence parent(Scope s, Chunk child) {
    access.current(s);
    return db.scoped(
        s,
        () -> {
          var rows =
              db.jdbc.query(
                  "SELECT c.body,d.id,d.title,v.id,v.version_label,v.source_hash FROM chunk c JOIN"
                      + " document d ON d.id=c.document_id JOIN document_version v ON"
                      + " v.id=c.version_id WHERE c.id=? AND c.tenant=? AND c.kind='PARENT' AND"
                      + " v.state IN ('ACTIVE','SUPERSEDED') AND EXISTS (SELECT 1 FROM document_acl"
                      + " a WHERE a.document_id=d.id AND a.tenant=c.tenant AND a.principal=?)",
                  (rs, i) -> {
                    Chunk p = Json.read(rs.getString(1), Chunk.class);
                    return new Evidence(
                        "E-" + p.id().substring(0, 16),
                        p.id(),
                        rs.getString(2),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(3),
                        p.section(),
                        p.text(),
                        p.textHash(),
                        rs.getString(6),
                        p.blockIds(),
                        p.locators(),
                        p.entities());
                  },
                  child.parentId(),
                  s.tenant(),
                  s.principal());
          require(rows.size() == 1, "ACCESS_DENIED");
          return rows.getFirst();
        });
  }

  public void verify(Scope s, Bundle b) {
    access.current(s);
    db.scoped(
        s,
        () -> {
          for (Evidence e : b.evidence()) {
            access.readable(s, e.documentId());
            var rows =
                db.jdbc.queryForList(
                    "SELECT c.body,v.source_hash,v.state FROM chunk c JOIN document_version v ON"
                        + " v.id=c.version_id WHERE c.id=? AND c.tenant=? AND v.id=?",
                    e.chunkId(),
                    s.tenant(),
                    e.versionId());
            require(rows.size() == 1, "SOURCE_CHANGED");
            Chunk c = Json.read((String) rows.getFirst().get("body"), Chunk.class);
            require(
                c.textHash().equals(e.textHash())
                    && c.text().equals(e.text())
                    && e.sourceHash().equals(rows.getFirst().get("source_hash"))
                    && !rows.getFirst().get("state").equals("DELETED"),
                "SOURCE_CHANGED");
          }
          return null;
        });
  }

  public void withdraw(Actor a, String vid) {
    require(a.has("ADMIN"), "ACCESS_DENIED");
    writer.scoped(
        new Scope(a.tenant(), a.principal(), 0, clock.millis()),
        () -> {
          writer.jdbc.queryForObject(
              "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, a.tenant());
          require(
              writer.jdbc.update(
                      "UPDATE document_version SET state='DELETED' WHERE id=? AND tenant=?",
                      vid,
                      a.tenant())
                  == 1,
              "NOT_FOUND");
          writer.jdbc.update("UPDATE tenant_policy SET epoch=epoch+1 WHERE tenant=?", a.tenant());
          return null;
        });
  }

  public static List<String> terms(String s) {
    return Arrays.stream(s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_-]+"))
        .filter(x -> !x.isBlank())
        .toList();
  }

  public static List<Hit> bm25(List<Chunk> chunks, String query, int k) {
    if (chunks.isEmpty()) return List.of();
    var docs = chunks.stream().map(c -> terms(c.searchText())).toList();
    double avg = docs.stream().mapToInt(List::size).average().orElse(1);
    var hits = new ArrayList<Hit>();
    for (int i = 0; i < chunks.size(); i++) {
      double score = 0;
      var doc = docs.get(i);
      for (String term : new HashSet<>(terms(query))) {
        long df = docs.stream().filter(d -> d.contains(term)).count(),
            tf = doc.stream().filter(term::equals).count();
        score +=
            Math.log(1 + (chunks.size() - df + 0.5) / (df + 0.5))
                * tf
                * 2.2
                / (tf + 1.2 * (0.25 + 0.75 * doc.size() / Math.max(1, avg)));
      }
      if (score > 0) hits.add(new Hit(chunks.get(i), score, "bm25-demo-reference"));
    }
    return rank(hits, k);
  }

  private static List<Hit> rank(List<Hit> hits, int k) {
    return hits.stream()
        .sorted(
            Comparator.comparingDouble(Hit::score).reversed().thenComparing(h -> h.chunk().id()))
        .limit(k)
        .toList();
  }

  public static double cosine(float[] a, float[] b) {
    require(a.length == b.length, "EMBEDDING_DIMENSION");
    double d = 0, x = 0, y = 0;
    for (int i = 0; i < a.length; i++) {
      d += a[i] * b[i];
      x += a[i] * a[i];
      y += b[i] * b[i];
    }
    return d / Math.sqrt(Math.max(1e-30, x * y));
  }
}
