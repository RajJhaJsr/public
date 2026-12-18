package com.example.nfr.core;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

class DatabaseControlsTest {
  JdbcTemplate db;
  TransactionTemplate tx;
  AuditStore audit;
  RunStore runs;
  Identity who = new Identity("acme", "analyst", Set.of("investigate", "review"));

  @BeforeEach
  void setup() {
    var source =
        new DriverManagerDataSource(
            "jdbc:h2:mem:"
                + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "sa",
            "");
    new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__platform.sql"))
        .execute(source);
    db = new JdbcTemplate(source);
    tx = new TransactionTemplate(new DataSourceTransactionManager(source));
    audit = new AuditStore(db, tx);
    runs = new RunStore(db, tx, audit);
  }

  RunInput input(String id) {
    return new RunInput(
        id,
        who,
        "payment",
        "P123",
        "Investigate",
        "payment-v1",
        "v1",
        List.of(),
        List.of(),
        Limits.defaults());
  }

  void submit(String id) {
    runs.submit(id, who, "request-" + id, "payment", "AgentRun", input(id), Limits.defaults());
  }

  @Test
  void sameRequestIsIdempotentAndChangedRequestConflicts() {
    submit("a");
    assertEquals(
        "a",
        runs.submit("b", who, "request-a", "payment", "AgentRun", input("b"), Limits.defaults()));
    assertEquals(1, db.queryForObject("select count(*) from outbox", Integer.class));
    var changed =
        new RunInput(
            "c",
            who,
            "payment",
            "P124",
            "Investigate",
            "payment-v1",
            "v1",
            List.of(),
            List.of(),
            Limits.defaults());
    assertThrows(
        Conflict.class,
        () ->
            runs.submit("c", who, "request-a", "payment", "AgentRun", changed, Limits.defaults()));
  }

  @Test
  void tenantCannotReadAnotherTenantRun() {
    submit("a");
    assertThrows(Denied.class, () -> runs.get("other", "a"));
    assertTrue(audit.events("other", "a").isEmpty());
  }

  @Test
  void auditDetectsMutationAndTailDeletion() {
    submit("a");
    audit.append("acme", "a", "event-2", "TEST", Map.of("value", 1));
    assertTrue(audit.verify("acme", "a"));
    db.update("update audit_events set payload='{}' where event_id='event-2'");
    assertFalse(audit.verify("acme", "a"));
    db.update("delete from audit_events where event_id='event-2'");
    assertFalse(audit.verify("acme", "a"));
  }

  @Test
  void duplicateAuditEventDoesNotExtendChain() {
    submit("a");
    audit.append("acme", "a", "stable", "TEST", Map.of());
    audit.append("acme", "a", "stable", "TEST", Map.of());
    assertEquals(2, audit.events("acme", "a").size());
    assertTrue(audit.verify("acme", "a"));
  }

  @Test
  void concurrentReservationsCannotOverspend() throws Exception {
    submit("a");
    db.update("update run_budget set token_limit=1000,cost_limit=1000 where run_id='a'");
    var budget = new BudgetLedger(db, tx);
    var pool = Executors.newFixedThreadPool(8);
    try {
      var tasks = new ArrayList<Callable<Boolean>>();
      for (int i = 0; i < 12; i++) {
        String id = "attempt-" + i;
        tasks.add(
            () -> {
              try {
                budget.reserve("a", id, 500, 500);
                return true;
              } catch (Exhausted e) {
                return false;
              }
            });
      }
      long successes = 0;
      for (var f : pool.invokeAll(tasks)) if (f.get()) successes++;
      assertEquals(2, successes);
      assertEquals(
          1000L,
          db.queryForObject("select reserved_tokens from run_budget where run_id='a'", Long.class));
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void unknownUsageRemainsChargedAndSettlementIsIdempotent() {
    submit("a");
    var ledger = new BudgetLedger(db, tx);
    ledger.reserve("a", "attempt", 100, 500);
    ledger.settle("attempt", -1, -1);
    ledger.settle("attempt", 0, 0);
    assertEquals(
        500L,
        db.queryForObject("select reserved_cost from run_budget where run_id='a'", Long.class));
  }

  @Test
  void approvalIsBoundToProposalAndIndependentReviewer() {
    submit("a");
    var proposal = new Proposal("REFUND", "P123", 1, 12500, "USD", "hash");
    runs.state("a", "WAITING_FOR_APPROVAL", null, proposal);
    assertThrows(
        Denied.class,
        () ->
            runs.approve(
                new Identity("acme", "analyst", Set.of("approve")), "a", "hash", "ACCEPT", "ok"));
    var reviewer = new Identity("acme", "reviewer", Set.of("approve"));
    assertThrows(Conflict.class, () -> runs.approve(reviewer, "a", "stale", "ACCEPT", "ok"));
    runs.approve(reviewer, "a", "hash", "ACCEPT", "ok");
    runs.approve(reviewer, "a", "hash", "ACCEPT", "ok");
    assertEquals(
        1, db.queryForObject("select count(*) from outbox where kind='APPROVE'", Integer.class));
    assertThrows(Conflict.class, () -> runs.approve(reviewer, "a", "hash", "OVERRIDE", "changed"));
  }

  @Test
  void finalizationReleasesCapacityOnlyOnce() {
    submit("a");
    runs.state("a", "COMPLETED", null, null);
    runs.state("a", "COMPLETED", null, null);
    assertEquals(
        0,
        db.queryForObject("select active from tenant_capacity where tenant='acme'", Integer.class));
  }

  @Test
  void retrievalCacheSeparatesTenantsAndScopesAndVersions() {
    var k = new KnowledgeStore(db, tx, new SimpleMeterRegistry());
    k.ingest("acme", "policy", "v1", "investigate", "Refund requires approval.");
    k.ingest("other", "policy", "v1", "investigate", "Refund is forbidden.");
    assertTrue(
        k.search(who, "investigate", "v1", "refund refund").get(0).text().contains("approval"));
    var other = new Identity("other", "analyst", Set.of("investigate"));
    assertTrue(
        k.search(other, "investigate", "v1", "refund refund").get(0).text().contains("forbidden"));
    assertTrue(k.search(who, "investigate", "v2", "refund").isEmpty());
    assertThrows(Denied.class, () -> k.search(other, "review", "v1", "refund"));
    assertThrows(
        Conflict.class, () -> k.ingest("acme", "policy", "v1", "investigate", "Changed policy"));
  }

  @Test
  void conversationUsesOptimisticConcurrencyAndRejectsReusedIds() {
    var c = new ConversationStore(db, tx);
    assertEquals(1, c.append("acme", "session", 0, "t1", Turn.user("payment P123")));
    assertThrows(Conflict.class, () -> c.append("acme", "session", 0, "t2", Turn.user("stale")));
    assertThrows(Conflict.class, () -> c.append("acme", "session", 1, "t1", Turn.user("changed")));
    assertTrue(c.load("other", "session").isEmpty());
  }

  @Test
  void rateLimitIsTenantScoped() {
    var rate = new RequestControls.RateLimiter(db, tx);
    for (int i = 0; i < 60; i++) rate.acquire("acme");
    assertThrows(Exhausted.class, () -> rate.acquire("acme"));
    assertDoesNotThrow(() -> rate.acquire("other"));
  }
}
