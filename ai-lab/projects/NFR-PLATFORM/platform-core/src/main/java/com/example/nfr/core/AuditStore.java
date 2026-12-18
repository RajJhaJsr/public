package com.example.nfr.core;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Hash chain detects tampering relative to a trusted head; it is NOT a WORM archive. */
@Component
public class AuditStore {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;

  public AuditStore(JdbcTemplate db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
  }

  public void append(String tenant, String run, String id, String kind, Object body) {
    tx.executeWithoutResult(
        s -> {
          var head =
              db.queryForMap("select seq,hash from audit_heads where run_id=? for update", run);
          if (db.queryForObject(
                  "select count(*) from audit_events where event_id=?", Integer.class, id)
              > 0) return;
          long seq = ((Number) head.get("seq")).longValue() + 1;
          String previous = head.get("hash").toString(), payload = Json.write(body);
          String hash = Json.hash(previous + "\n" + seq + "\n" + id + "\n" + kind + "\n" + payload);
          db.update(
              "insert into audit_events(event_id,run_id,tenant,seq,kind,payload,previous_hash,hash)"
                  + " values(?,?,?,?,?,?,?,?)",
              id,
              run,
              tenant,
              seq,
              kind,
              payload,
              previous,
              hash);
          db.update("update audit_heads set seq=?,hash=? where run_id=?", seq, hash, run);
        });
  }

  public List<Map<String, Object>> events(String tenant, String run) {
    return db.queryForList(
        "select seq,kind,payload,previous_hash,hash,created_at from audit_events where tenant=? and"
            + " run_id=? order by seq",
        tenant,
        run);
  }

  public boolean verify(String tenant, String run) {
    var events =
        db.queryForList(
            "select * from audit_events where tenant=? and run_id=? order by seq", tenant, run);
    String previous = "ROOT";
    long seq = 0;
    for (var e : events) {
      seq++;
      String expected =
          Json.hash(
              previous
                  + "\n"
                  + seq
                  + "\n"
                  + e.get("event_id")
                  + "\n"
                  + e.get("kind")
                  + "\n"
                  + e.get("payload"));
      if (((Number) e.get("seq")).longValue() != seq
          || !previous.equals(e.get("previous_hash"))
          || !expected.equals(e.get("hash"))) return false;
      previous = expected;
    }
    var heads = db.queryForList("select seq,hash from audit_heads where run_id=?", run);
    return heads.size() == 1
        && ((Number) heads.get(0).get("seq")).longValue() == seq
        && previous.equals(heads.get(0).get("hash"));
  }
}
