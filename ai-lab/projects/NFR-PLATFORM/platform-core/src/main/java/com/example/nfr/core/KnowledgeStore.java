package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import com.github.benmanes.caffeine.cache.*;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Small, versioned approved corpus. Tenant/scope filtering precedes ranking and caching. */
@Component
public class KnowledgeStore {
  private record Key(String tenant, String scope, String version, String query) {}

  private final Cache<Key, List<Evidence>> cache =
      Caffeine.newBuilder().maximumSize(1000).expireAfterWrite(Duration.ofMinutes(5)).build();
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final MeterRegistry metrics;

  public KnowledgeStore(JdbcTemplate db, TransactionTemplate tx, MeterRegistry metrics) {
    this.db = db;
    this.tx = tx;
    this.metrics = metrics;
  }

  public void ingest(String tenant, String document, String version, String scope, String text) {
    if (!document.matches("[A-Za-z0-9_-]{1,80}")
        || !version.matches("[A-Za-z0-9_.-]{1,40}")
        || text.isBlank()
        || text.length() > 64000) throw new Invalid("INVALID_DOCUMENT");
    tx.executeWithoutResult(
        s -> {
          var old =
              db.queryForList(
                  "select content_hash from knowledge_documents where tenant=? and doc_id=? and"
                      + " version=? for update",
                  tenant,
                  document,
                  version);
          if (!old.isEmpty()) {
            if (!old.get(0).get("content_hash").equals(Json.hash(text)))
              throw new Conflict("IMMUTABLE_DOCUMENT_VERSION");
            return;
          }
          db.update(
              "insert into knowledge_documents(tenant,doc_id,version,scope,content_hash)"
                  + " values(?,?,?,?,?)",
              tenant,
              document,
              version,
              scope,
              Json.hash(text));
          int index = 0;
          for (int from = 0; from < text.length(); from += 800) {
            String chunk = text.substring(from, Math.min(text.length(), from + 1000));
            db.update(
                "insert into knowledge_chunks(tenant,chunk_id,version,scope,content)"
                    + " values(?,?,?,?,?)",
                tenant,
                document + ":" + (index++),
                version,
                scope,
                chunk);
          }
        });
    cache.invalidateAll();
  }

  public List<Evidence> search(Identity who, String scope, String version, String query) {
    who.require(scope);
    if (query == null || query.length() > 512) throw new Invalid("QUERY_TOO_LONG");
    Key key = new Key(who.tenant(), scope, version, query.toLowerCase(Locale.ROOT).strip());
    var cached = cache.getIfPresent(key);
    metrics.counter("nfr.retrieval.cache", "result", cached == null ? "miss" : "hit").increment();
    if (cached != null) return cached;
    var terms = new HashSet<>(Arrays.asList(key.query().split("\\W+")));
    var rows =
        db.query(
            "select chunk_id,version,content from knowledge_chunks where tenant=? and scope=? and"
                + " version=? order by chunk_id limit 1000",
            (r, n) ->
                new Evidence(r.getString(1) + ":" + r.getString(2), r.getString(2), r.getString(3)),
            who.tenant(),
            scope,
            version);
    var result =
        rows.stream()
            .filter(e -> score(e.text(), terms) > 0)
            .sorted(
                Comparator.<Evidence>comparingInt(e -> score(e.text(), terms))
                    .reversed()
                    .thenComparing(Evidence::id))
            .limit(3)
            .toList();
    cache.put(key, result);
    return result;
  }

  private int score(String text, Set<String> terms) {
    String t = text.toLowerCase(Locale.ROOT);
    return (int) terms.stream().filter(w -> w.length() > 2 && t.contains(w)).count();
  }
}
