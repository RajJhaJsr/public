package com.example.nfr.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class BudgetLedger {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;

  public BudgetLedger(JdbcTemplate db, TransactionTemplate tx) {
    this.db = db;
    this.tx = tx;
  }

  public void reserve(String run, String reservation, long tokens, long cost) {
    if (tokens < 0 || cost < 0) throw new Types.Invalid("NEGATIVE_RESERVATION");
    tx.executeWithoutResult(
        s -> {
          db.queryForMap("select * from run_budget where run_id=? for update", run);
          if (db.queryForObject(
                  "select count(*) from model_reservations where id=?", Integer.class, reservation)
              > 0) return;
          int updated =
              db.update(
                  "update run_budget set"
                      + " reserved_tokens=reserved_tokens+?,reserved_cost=reserved_cost+?,calls=calls+1"
                      + " where run_id=? and reserved_tokens+?<=token_limit and"
                      + " reserved_cost+?<=cost_limit and calls<call_limit",
                  tokens,
                  cost,
                  run,
                  tokens,
                  cost);
          if (updated != 1) throw new Types.Exhausted("MODEL_BUDGET_EXHAUSTED");
          db.update(
              "insert into model_reservations(id,run_id,tokens,cost) values(?,?,?,?)",
              reservation,
              run,
              tokens,
              cost);
        });
  }

  public void settle(String reservation, long actualTokens, long actualCost) {
    tx.executeWithoutResult(
        s -> {
          var r =
              db.queryForMap("select * from model_reservations where id=? for update", reservation);
          if (Boolean.TRUE.equals(r.get("settled"))) return;
          long tokens = ((Number) r.get("tokens")).longValue(),
              cost = ((Number) r.get("cost")).longValue();
          // Missing usage remains fully charged. Never refund an ambiguous failed attempt.
          if (actualTokens >= 0 && actualCost >= 0)
            db.update(
                "update run_budget set"
                    + " reserved_tokens=reserved_tokens+?,reserved_cost=reserved_cost+? where"
                    + " run_id=?",
                actualTokens - tokens,
                actualCost - cost,
                r.get("run_id"));
          db.update("update model_reservations set settled=true where id=?", reservation);
        });
  }
}
