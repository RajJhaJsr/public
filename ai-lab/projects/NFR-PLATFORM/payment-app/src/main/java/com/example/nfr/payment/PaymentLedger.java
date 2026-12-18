package com.example.nfr.payment;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executable local business-system simulator. Replace at this boundary for a real payment service.
 */
@Component
public class PaymentLedger implements BusinessActions {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final AuditStore audit;

  public PaymentLedger(JdbcTemplate db, TransactionTemplate tx, AuditStore audit) {
    this.db = db;
    this.tx = tx;
    this.audit = audit;
  }

  public Payment get(String tenant, String id) {
    var rows =
        db.query(
            "select * from payments where tenant=? and id=?",
            (r, n) ->
                new Payment(
                    r.getString("tenant"),
                    r.getString("id"),
                    r.getInt("version"),
                    r.getString("status"),
                    r.getLong("amount_cents"),
                    r.getString("currency")),
            tenant,
            id);
    if (rows.isEmpty()) throw new Denied("PAYMENT_NOT_ACCESSIBLE");
    return rows.get(0);
  }

  @Override
  public Proposal propose(RunInput run, Answer answer) {
    if (!answer.recommendation().equals("REFUND")) return null;
    var p = get(run.identity().tenant(), run.resourceId());
    if (!run.policyVersion().equals("v1")
        || !p.status().equals("DUPLICATE")
        || p.amountCents() <= 0
        || p.amountCents() > 50000) throw new Denied("REFUND_POLICY_DENIED");
    String hash =
        Json.hash(
            Json.write(
                List.of(
                    run.runId(),
                    p.tenant(),
                    p.id(),
                    p.version(),
                    p.amountCents(),
                    p.currency(),
                    "REFUND",
                    run.policyVersion())));
    return new Proposal("REFUND", p.id(), p.version(), p.amountCents(), p.currency(), hash);
  }

  @Override
  public String execute(RunInput run, Proposal proposal, Approval approval) {
    return tx.execute(
        s -> {
          var r =
              db.queryForMap(
                  "select * from runs where id=? and tenant=? for update",
                  run.runId(),
                  run.identity().tenant());
          if (r.get("approval") == null
              || !r.get("approval").equals(Json.write(approval))
              || !approval.decision().equals("ACCEPT")
              || approval.reviewer().equals(run.identity().subject())
              || !proposal.hash().equals(approval.proposalHash()))
            throw new Denied("APPROVAL_NOT_VALID");
          String key = run.runId() + ":refund", requestHash = Json.hash(Json.write(proposal));
          var old =
              db.queryForList(
                  "select request_hash,result from business_actions where operation_key=?", key);
          if (!old.isEmpty()) {
            if (!requestHash.equals(old.get(0).get("request_hash")))
              throw new Conflict("OPERATION_KEY_REUSED");
            return old.get(0).get("result").toString();
          }
          var current = propose(run, new Answer("Revalidate", List.of("policy"), "REFUND"));
          if (!current.equals(proposal)) throw new Conflict("STALE_PAYMENT_PROPOSAL");
          if (db.update(
                  "update payments set status='REFUNDED',version=version+1 where tenant=? and id=?"
                      + " and version=? and status='DUPLICATE'",
                  run.identity().tenant(),
                  proposal.resourceId(),
                  proposal.version())
              != 1) throw new Conflict("PAYMENT_CHANGED");
          db.update(
              "insert into business_actions(operation_key,request_hash,tenant,resource_id,result)"
                  + " values(?,?,?,?,?)",
              key,
              requestHash,
              run.identity().tenant(),
              proposal.resourceId(),
              "REFUND_RECORDED");
          audit.append(
              run.identity().tenant(),
              run.runId(),
              key,
              "ACTION_EXECUTED",
              Map.of(
                  "proposal",
                  proposal,
                  "reviewer",
                  approval.reviewer(),
                  "result",
                  "REFUND_RECORDED"));
          return "REFUND_RECORDED";
        });
  }
}
