package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class RunStore {
  private final JdbcTemplate db;
  private final TransactionTemplate tx;
  private final AuditStore audit;

  public RunStore(JdbcTemplate db, TransactionTemplate tx, AuditStore audit) {
    this.db = db;
    this.tx = tx;
    this.audit = audit;
  }

  public String submit(
      String id,
      Identity who,
      String key,
      String domain,
      String workflow,
      Object input,
      Limits limits) {
    if (key == null || !key.matches("[A-Za-z0-9_.-]{8,100}"))
      throw new Invalid("IDEMPOTENCY_KEY_REQUIRED");
    String serialized = Json.write(input);
    com.fasterxml.jackson.databind.node.ObjectNode canonical = Json.MAPPER.valueToTree(input);
    canonical.put("runId", "<run-id>");
    String hash = Json.hash(Json.write(canonical));
    // Acquire tenant lock before idempotency check: concurrent identical submissions serialize.
    ensureTenant(who.tenant());
    return tx.execute(
        s -> {
          db.queryForMap("select * from tenant_capacity where tenant=? for update", who.tenant());
          var old =
              db.queryForList(
                  "select id,request_hash from runs where tenant=? and request_key=?",
                  who.tenant(),
                  key);
          if (!old.isEmpty()) {
            if (!hash.equals(old.get(0).get("request_hash")))
              throw new Conflict("IDEMPOTENCY_PAYLOAD_MISMATCH");
            return old.get(0).get("id").toString();
          }
          if (db.update(
                  "update tenant_capacity set active=active+1 where tenant=? and active<20",
                  who.tenant())
              != 1) throw new Exhausted("TENANT_ACTIVE_RUN_LIMIT");
          createRows(id, who, domain, key, hash, limits);
          db.update("update runs set request_payload=? where id=?", serialized, id);
          enqueue(id + ":start", id, "START", new StartCommand(workflow, serialized));
          audit.append(
              who.tenant(),
              id,
              id + ":submitted",
              "SUBMITTED",
              Map.of("actor", who.subject(), "domain", domain, "inputHash", hash));
          return id;
        });
  }

  private void ensureTenant(String tenant) {
    try {
      db.update("insert into tenant_capacity(tenant,active) values(?,0)", tenant);
    } catch (org.springframework.dao.DuplicateKeyException ignored) {
    }
  }

  private void createRows(
      String id, Identity who, String domain, String key, String hash, Limits limits) {
    db.update(
        "insert into runs(id,tenant,requester,request_key,request_hash,domain,status)"
            + " values(?,?,?,?,?,?,?)",
        id,
        who.tenant(),
        who.subject(),
        key,
        hash,
        domain,
        "QUEUED");
    db.update("insert into audit_heads(run_id,seq,hash) values(?,0,'ROOT')", id);
    db.update(
        "insert into run_budget(run_id,token_limit,cost_limit,call_limit) values(?,?,?,?)",
        id,
        limits.tokens(),
        limits.costMicros(),
        limits.turns() * 3);
  }

  /** Children have separate rows/audit, but charge the parent's shared model budget. */
  public void child(RunInput input) {
    tx.executeWithoutResult(
        s -> {
          if (db.queryForObject(
                  "select count(*) from runs where id=?", Integer.class, input.runId())
              > 0) return;
          createRows(
              input.runId(),
              input.identity(),
              input.domain(),
              input.runId(),
              Json.hash(Json.write(input)),
              input.limits());
        });
  }

  public Map<String, Object> get(String tenant, String id) {
    var rows = db.queryForList("select * from runs where tenant=? and id=?", tenant, id);
    if (rows.isEmpty()) throw new Denied("RUN_NOT_ACCESSIBLE");
    return rows.get(0);
  }

  public void state(String id, String status, Object result, Proposal proposal) {
    tx.executeWithoutResult(
        s -> {
          var r = db.queryForMap("select * from runs where id=? for update", id);
          String old = r.get("status").toString();
          if (terminal(old)) return;
          db.update(
              "update runs set status=?,result=?,proposal=?,updated_at=current_timestamp where"
                  + " id=?",
              status,
              result == null ? null : Json.write(result),
              proposal == null ? null : Json.write(proposal),
              id);
          if (terminal(status) && !id.contains("--unit--"))
            db.update(
                "update tenant_capacity set active=case when active>0 then active-1 else 0 end"
                    + " where tenant=?",
                r.get("tenant"));
          audit.append(
              r.get("tenant").toString(),
              id,
              id + ":state:" + status,
              "STATE",
              Map.of("from", old, "to", status));
        });
  }

  public void approve(
      Identity who, String id, String proposalHash, String decision, String reason) {
    who.require("approve");
    if (decision == null
        || !Set.of("ACCEPT", "NEEDS_REVISION", "OVERRIDE").contains(decision)
        || reason == null
        || reason.isBlank()
        || reason.length() > 2000) throw new Invalid("INVALID_REVIEW");
    tx.executeWithoutResult(
        s -> {
          var r =
              db.queryForList(
                  "select * from runs where tenant=? and id=? for update", who.tenant(), id);
          if (r.isEmpty()) throw new Denied("RUN_NOT_ACCESSIBLE");
          var row = r.get(0);
          if (who.subject().equals(row.get("requester"))) throw new Denied("SEPARATION_OF_DUTIES");
          if (!"WAITING_FOR_APPROVAL".equals(row.get("status")))
            throw new Conflict("NOT_WAITING_FOR_APPROVAL");
          Proposal p = Json.read(row.get("proposal").toString(), Proposal.class);
          if (!p.hash().equals(proposalHash)) throw new Conflict("PROPOSAL_CHANGED");
          Approval approval = new Approval(decision, proposalHash, who.subject(), reason);
          if (row.get("approval") != null) {
            if (!row.get("approval").equals(Json.write(approval)))
              throw new Conflict("APPROVAL_ALREADY_RECORDED");
            return;
          }
          db.update("update runs set approval=? where id=?", Json.write(approval), id);
          enqueue(id + ":approval", id, "APPROVE", new ApprovalCommand(id, approval));
          audit.append(who.tenant(), id, id + ":approval", "REVIEW_DECISION", approval);
        });
  }

  public void cancel(Identity who, String id) {
    var run = get(who.tenant(), id);
    who.require("contract".equals(run.get("domain")) ? "review" : "investigate");
    tx.executeWithoutResult(
        s -> {
          enqueue(id + ":cancel", id, "CANCEL", Map.of());
          audit.append(
              who.tenant(),
              id,
              id + ":cancel-request",
              "CANCEL_REQUESTED",
              Map.of("actor", who.subject()));
        });
  }

  private void enqueue(String id, String run, String kind, Object payload) {
    if (db.queryForObject("select count(*) from outbox where id=?", Integer.class, id) > 0) return;
    db.update(
        "insert into outbox(id,run_id,kind,payload,trace_context,state) values(?,?,?,?,?,'NEW')",
        id,
        run,
        kind,
        Json.write(payload),
        Json.write(TraceHeaders.capture()));
  }

  public void feedback(
      Identity who,
      String id,
      String classification,
      String reason,
      String edited,
      Boolean downstream) {
    who.require("review");
    get(who.tenant(), id);
    if (classification == null
        || !Set.of("ACCEPT", "NEEDS_REVISION", "OVERRIDE").contains(classification))
      throw new Invalid("INVALID_CLASSIFICATION");
    if (reason == null || reason.length() > 2000 || edited != null && edited.length() > 16000)
      throw new Invalid("FEEDBACK_TOO_LARGE");
    String feedbackId = UUID.randomUUID().toString();
    tx.executeWithoutResult(
        s -> {
          db.update(
              "insert into"
                  + " outcomes(id,tenant,run_id,classification,reviewer,reason,edited_output,downstream_success)"
                  + " values(?,?,?,?,?,?,?,?)",
              feedbackId,
              who.tenant(),
              id,
              classification,
              who.subject(),
              reason,
              edited,
              downstream);
          audit.append(
              who.tenant(),
              id,
              feedbackId,
              "BUSINESS_OUTCOME",
              Map.of(
                  "classification",
                  classification,
                  "actor",
                  who.subject(),
                  "reason",
                  reason,
                  "downstream",
                  String.valueOf(downstream)));
        });
  }

  public static boolean terminal(String status) {
    return Set.of(
            "COMPLETED",
            "FAILED",
            "CANCELLED",
            "EXPIRED",
            "NEEDS_REVISION",
            "OVERRIDDEN",
            "INCOMPLETE",
            "BUDGET_EXHAUSTED")
        .contains(status);
  }
}
