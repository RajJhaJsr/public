package dev.copilot;

import static dev.copilot.Types.*;

import java.time.Clock;
import java.util.*;

/** Short transactions only. No external inference or retrieval runs while holding a run lock. */
public final class Runs {
  public record Run(
      String id,
      String tenant,
      String principal,
      State state,
      long revision,
      long fence,
      String owner,
      long leaseUntil,
      long createdAt,
      long updatedAt,
      long activeMs,
      long waitMs,
      RunData data,
      String reason) {}

  public record Lease(String id, String owner, long fence, State state, RunData data) {}

  final Db db;
  final Clock clock;
  final Access access;
  private final Policy policy = new Policy();

  public Runs(Db db, Clock clock, Access access) {
    this.db = db;
    this.clock = clock;
    this.access = access;
  }

  public Run submit(Actor a, String key, Task t, String mode) {
    text(key, 120, "IDEMPOTENCY_KEY");
    policy.task(t);
    Scope scope = access.scope(a);
    return db.tx(
        () -> {
          db.jdbc.queryForObject(
              "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, a.tenant());
          var rows =
              db.jdbc.queryForList(
                  "SELECT id,request_hash FROM workflow_run WHERE tenant=? AND principal=? AND"
                      + " idempotency_key=?",
                  a.tenant(),
                  a.principal(),
                  key);
          if (!rows.isEmpty()) {
            require(
                rows.getFirst().get("request_hash").equals(Json.hash(t)), "IDEMPOTENCY_CONFLICT");
            return get((String) rows.getFirst().get("id"));
          }
          require(
              db.jdbc.queryForObject(
                      "SELECT count(*) FROM workflow_run WHERE tenant=? AND state NOT IN"
                          + " ('COMPLETED','PARTIAL','ABSTAINED','REJECTED','FAILED','CANCELLED','EXPIRED')",
                      Integer.class,
                      a.tenant())
                  < 100,
              "ADMISSION_CAPACITY");
          String id = UUID.randomUUID().toString();
          RunData d = new RunData();
          d.task = t;
          d.scope = scope;
          d.verificationMode = mode;
          long now = clock.millis();
          db.jdbc.update(
              "INSERT INTO"
                  + " workflow_run(id,tenant,principal,idempotency_key,request_hash,state,revision,fence,lease_until,created_at,updated_at,active_ms,wait_ms,data)"
                  + " VALUES (?,?,?,?,?,'ACCEPTED',0,0,0,?,?,0,0,?)",
              id,
              a.tenant(),
              a.principal(),
              key,
              Json.hash(t),
              now,
              now,
              Json.write(d));
          event(id, d, "AUTHORIZATION", "RUN_ACCEPTED", Map.of("policy", Policy.VERSION));
          return get(id);
        });
  }

  public Run get(String id) {
    var rows =
        db.jdbc.query(
            "SELECT * FROM workflow_run WHERE id=?",
            (r, n) ->
                new Run(
                    r.getString("id"),
                    r.getString("tenant"),
                    r.getString("principal"),
                    State.valueOf(r.getString("state")),
                    r.getLong("revision"),
                    r.getLong("fence"),
                    r.getString("lease_owner"),
                    r.getLong("lease_until"),
                    r.getLong("created_at"),
                    r.getLong("updated_at"),
                    r.getLong("active_ms"),
                    r.getLong("wait_ms"),
                    Json.read(r.getString("data"), RunData.class),
                    r.getString("reason")),
            id);
    require(rows.size() == 1, "NOT_FOUND");
    return rows.getFirst();
  }

  public Run owned(Actor a, String id, boolean reviewer) {
    Run r = get(id);
    require(
        r.tenant().equals(a.tenant())
            && (r.principal().equals(a.principal()) || reviewer && a.has("REVIEWER")),
        "NOT_FOUND");
    access.enabled(a.tenant(), a.principal());
    return r;
  }

  Run lock(String id) {
    db.jdbc.queryForObject("SELECT id FROM workflow_run WHERE id=? FOR UPDATE", String.class, id);
    return get(id);
  }

  Run valid(Lease l) {
    Run r = lock(l.id());
    require(
        !r.state().terminal()
            && !r.state().waiting()
            && r.fence() == l.fence()
            && Objects.equals(r.owner(), l.owner())
            && r.leaseUntil() > clock.millis(),
        "STALE_LEASE");
    require(clock.millis() - r.createdAt() <= Policy.AGE_MS, "RUN_EXPIRED");
    require(
        r.activeMs() + Math.max(0, clock.millis() - r.updatedAt()) <= Policy.ACTIVE_MS,
        "ACTIVE_DEADLINE");
    return r;
  }

  public void check(Lease l) {
    db.tx(
        () -> {
          valid(l);
          access.current(l.data().scope);
          return null;
        });
  }

  public List<String> ready(int max) {
    return db.jdbc.queryForList(
        "SELECT id FROM workflow_run WHERE state NOT IN"
            + " ('AWAITING_REVIEW','AWAITING_INPUT','COMPLETED','PARTIAL','ABSTAINED','REJECTED','FAILED','CANCELLED','EXPIRED')"
            + " AND lease_until<=? ORDER BY created_at LIMIT ?",
        String.class,
        clock.millis(),
        max);
  }

  public Optional<Lease> claim(String id, String owner) {
    return db.tx(
        () -> {
          Run r = lock(id);
          long now = clock.millis();
          if (r.state().terminal() || r.state().waiting() || r.leaseUntil() > now)
            return Optional.empty();
          long active =
              r.activeMs()
                  + (r.state() == State.ACCEPTED && r.fence() == 0
                      ? 0
                      : Math.max(0, now - r.updatedAt()));
          if (now - r.createdAt() > Policy.AGE_MS
              || active >= Policy.ACTIVE_MS
              || r.state() == State.ACCEPTED
                  && r.fence() == 0
                  && now - r.createdAt() > Policy.ADMISSION_MS) {
            terminal(r, State.EXPIRED, "DEADLINE");
            return Optional.empty();
          }
          db.jdbc.update(
              "UPDATE workflow_run SET"
                  + " fence=fence+1,lease_owner=?,lease_until=?,updated_at=?,active_ms=? WHERE"
                  + " id=?",
              owner,
              now + 90000,
              now,
              active,
              id);
          return Optional.of(new Lease(id, owner, r.fence() + 1, r.state(), r.data()));
        });
  }

  public void checkpoint(Lease l, State next, String reason) {
    db.tx(
        () -> {
          Run r = valid(l);
          RunData d = l.data();
          d.used = r.data().used;
          long now = clock.millis();
          db.jdbc.update(
              "UPDATE workflow_run SET"
                  + " state=?,revision=revision+1,lease_owner=NULL,lease_until=0,updated_at=?,active_ms=?,data=?,reason=?"
                  + " WHERE id=?",
              next.name(),
              now,
              r.activeMs() + Math.max(0, now - r.updatedAt()),
              Json.write(d),
              reason,
              l.id());
          event(
              l.id(),
              d,
              next.terminal() ? "TERMINAL" : "TRANSITION",
              next.name(),
              Map.of("reason", reason == null ? "" : reason));
          return null;
        });
  }

  void terminal(Run r, State state, String reason) {
    db.jdbc.update(
        "UPDATE workflow_run SET"
            + " state=?,reason=?,fence=fence+1,revision=revision+1,lease_owner=NULL,lease_until=0,updated_at=?"
            + " WHERE id=?",
        state.name(),
        reason,
        clock.millis(),
        r.id());
    db.jdbc.update(
        "UPDATE review_task SET status='INVALIDATED',revision=revision+1 WHERE run_id=? AND"
            + " status='OPEN'",
        r.id());
    event(r.id(), r.data(), "TERMINAL", state.name(), Map.of("reason", reason));
  }

  public void fail(Lease l, State state, String reason) {
    require(state.terminal(), "TERMINAL_STATE_REQUIRED");
    db.tx(
        () -> {
          Run r = lock(l.id());
          if (!r.state().terminal()
              && r.fence() == l.fence()
              && Objects.equals(r.owner(), l.owner())) terminal(r, state, reason);
          return null;
        });
  }

  public void cancel(Actor a, String id) {
    db.tx(
        () -> {
          Run r = owned(a, id, false);
          r = lock(r.id());
          if (!r.state().terminal()) terminal(r, State.CANCELLED, "USER_CANCELLED");
          return null;
        });
  }

  public void reserve(Lease l, Resource resource, int amount, String role) {
    db.tx(
        () -> {
          Run r = valid(l);
          RunData d = r.data();
          policy.reserve(d.used, resource, amount, l.data().humanPhase);
          String id = UUID.randomUUID().toString();
          db.jdbc.update(
              "INSERT INTO budget_ledger VALUES (?,?,?,?,?,NULL,'RESERVED',?)",
              id,
              l.id(),
              resource.name(),
              role,
              amount,
              clock.millis());
          db.jdbc.update("UPDATE workflow_run SET data=? WHERE id=?", Json.write(d), l.id());
          l.data().used = d.used;
          event(
              l.id(),
              l.data(),
              "RESERVATION",
              resource.name(),
              Map.of("id", id, "amount", amount, "humanPhase", l.data().humanPhase));
          return null;
        });
  }

  public String modelStart(Lease l, Role role, String identity, String promptHash, int tokens) {
    return db.tx(
        () -> {
          Run r = valid(l);
          RunData d = r.data();
          policy.reserve(d.used, Resource.CHAT_ATTEMPTS, 1, l.data().humanPhase);
          policy.reserve(d.used, Resource.CHAT_TOKENS, tokens, l.data().humanPhase);
          String id = UUID.randomUUID().toString();
          db.jdbc.update(
              "INSERT INTO budget_ledger VALUES (?,?,?,?,?,NULL,'RESERVED',?)",
              id,
              l.id(),
              Resource.CHAT_TOKENS.name(),
              role.name(),
              tokens,
              clock.millis());
          db.jdbc.update(
              "INSERT INTO model_attempt VALUES (?,?,?,?,?,'DISPATCHED',?,NULL,NULL,NULL,?)",
              id,
              l.id(),
              role.name(),
              identity,
              promptHash,
              tokens,
              clock.millis());
          db.jdbc.update("UPDATE workflow_run SET data=? WHERE id=?", Json.write(d), l.id());
          l.data().used = d.used;
          event(
              l.id(),
              l.data(),
              "MODEL_ALLOWED",
              role.name(),
              Map.of(
                  "attempt",
                  id,
                  "reservedTokens",
                  tokens,
                  "model",
                  identity,
                  "promptHash",
                  promptHash,
                  "humanPhase",
                  l.data().humanPhase));
          return id;
        });
  }

  public void modelFinish(Lease l, String attempt, ModelReply reply) {
    db.tx(
        () -> {
          Run r = valid(l);
          var row =
              db.jdbc.queryForMap(
                  "SELECT * FROM model_attempt WHERE id=? AND run_id=?", attempt, l.id());
          require(row.get("status").equals("DISPATCHED"), "MODEL_ATTEMPT_SETTLED");
          int reserved = ((Number) row.get("reserved_tokens")).intValue();
          boolean known =
              reply.inputTokens() != null
                  && reply.outputTokens() != null
                  && reply.inputTokens() >= 0
                  && reply.outputTokens() >= 0;
          int actual = known ? reply.inputTokens() + reply.outputTokens() : reserved;
          require(actual <= reserved, "PROVIDER_USAGE_EXCEEDS_RESERVATION");
          RunData d = r.data();
          if (known) d.used.compute(Resource.CHAT_TOKENS, (k, v) -> v - (reserved - actual));
          db.jdbc.update("UPDATE workflow_run SET data=? WHERE id=?", Json.write(d), l.id());
          l.data().used = d.used;
          db.jdbc.update(
              "UPDATE budget_ledger SET actual=?,status=? WHERE id=?",
              known ? actual : null,
              known ? "SETTLED" : "UNKNOWN_USAGE",
              attempt);
          db.jdbc.update(
              "UPDATE model_attempt SET status=?,input_tokens=?,output_tokens=?,output_hash=? WHERE"
                  + " id=?",
              known ? "COMPLETED" : "UNKNOWN_USAGE",
              reply.inputTokens(),
              reply.outputTokens(),
              Json.sha(reply.content()),
              attempt);
          event(
              l.id(),
              l.data(),
              "MODEL_RESULT",
              (String) row.get("role"),
              Map.of(
                  "attempt",
                  attempt,
                  "outputHash",
                  Json.sha(reply.content()),
                  "truncated",
                  reply.truncated()));
          return null;
        });
  }

  public long remaining(Lease l) {
    Run r = get(l.id());
    return Math.max(0, Policy.ACTIVE_MS - r.activeMs() - (clock.millis() - r.updatedAt()));
  }

  public void artifact(Lease l, String kind, Object value) {
    db.tx(
        () -> {
          valid(l);
          String hash = Json.hash(value);
          if (db.jdbc.queryForObject(
                  "SELECT count(*) FROM run_artifact WHERE run_id=? AND kind=? AND hash=?",
                  Integer.class,
                  l.id(),
                  kind,
                  hash)
              == 0)
            db.jdbc.update(
                "INSERT INTO run_artifact VALUES (?,?,?,?,?,?)",
                UUID.randomUUID().toString(),
                l.id(),
                kind,
                hash,
                Json.write(value),
                clock.millis());
          return null;
        });
  }

  public List<Map<String, Object>> artifacts(String id, String kind) {
    return db.jdbc.queryForList(
        "SELECT id,hash,body,created_at FROM run_artifact WHERE run_id=? AND kind=? ORDER BY"
            + " created_at,id",
        id,
        kind);
  }

  public void event(Lease l, String kind, String action, Object details) {
    db.tx(
        () -> {
          valid(l);
          event(l.id(), l.data(), kind, action, details);
          return null;
        });
  }

  void event(String id, RunData d, String kind, String action, Object details) {
    db.jdbc.update(
        "INSERT INTO"
            + " trajectory_event(run_id,kind,action,task_hash,plan_hash,bundle_hash,candidate_hash,scope_hash,details,created_at)"
            + " VALUES (?,?,?,?,?,?,?,?,?,?)",
        id,
        kind,
        action,
        Json.hash(d.task),
        d.plan == null ? null : Json.hash(d.plan),
        d.bundle == null ? null : d.bundle.hash(),
        d.candidate == null ? null : d.candidate.hash(),
        Json.hash(d.scope),
        Json.write(details),
        clock.millis());
  }

  public List<Event> events(String id) {
    return db.jdbc.query(
        "SELECT * FROM trajectory_event WHERE run_id=? ORDER BY seq",
        (r, n) ->
            new Event(
                r.getLong("seq"),
                id,
                r.getString("kind"),
                r.getString("action"),
                r.getString("task_hash"),
                r.getString("plan_hash"),
                r.getString("bundle_hash"),
                r.getString("candidate_hash"),
                r.getString("scope_hash"),
                r.getString("details"),
                r.getLong("created_at")),
        id);
  }

  public void expireWaits() {
    var ids =
        db.jdbc.queryForList(
            "SELECT id FROM workflow_run WHERE state IN ('AWAITING_REVIEW','AWAITING_INPUT') AND"
                + " (created_at<? OR updated_at+?-wait_ms<?)",
            String.class,
            clock.millis() - Policy.AGE_MS,
            Policy.WAIT_MS,
            clock.millis());
    for (String id : ids)
      db.tx(
          () -> {
            Run r = lock(id);
            if (r.state().waiting()) terminal(r, State.EXPIRED, "WAIT_EXPIRED");
            return null;
          });
  }
}
