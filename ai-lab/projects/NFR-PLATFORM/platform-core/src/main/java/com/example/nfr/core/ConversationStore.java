package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class ConversationStore {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;

  public ConversationStore(JdbcTemplate db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
  }

  public long append(
      String tenant, String session, long expectedVersion, String turnId, Turn turn) {
    try {
      db.update("insert into conversations(tenant,id,version) values(?,?,0)", tenant, session);
    } catch (org.springframework.dao.DuplicateKeyException ignored) {
    }
    return tx.execute(
        s -> {
          var row =
              db.queryForMap(
                  "select version from conversations where tenant=? and id=? for update",
                  tenant,
                  session);
          long current = ((Number) row.get("version")).longValue();
          var old =
              db.queryForList(
                  "select seq,payload from conversation_turns where tenant=? and turn_id=?",
                  tenant,
                  turnId);
          if (!old.isEmpty()) {
            if (!old.get(0).get("payload").equals(Json.write(turn)))
              throw new Conflict("TURN_ID_REUSED");
            return ((Number) old.get(0).get("seq")).longValue();
          }
          if (current != expectedVersion) throw new Conflict("CONVERSATION_VERSION_CONFLICT");
          db.update(
              "insert into conversation_turns(tenant,session_id,turn_id,seq,payload)"
                  + " values(?,?,?,?,?)",
              tenant,
              session,
              turnId,
              current + 1,
              Json.write(turn));
          db.update(
              "update conversations set version=version+1 where tenant=? and id=?",
              tenant,
              session);
          return current + 1;
        });
  }

  public List<Turn> load(String tenant, String session) {
    return db.query(
        "select payload from conversation_turns where tenant=? and session_id=? order by seq",
        (r, n) -> Json.read(r.getString(1), Turn.class),
        tenant,
        session);
  }
}
