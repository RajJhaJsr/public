package com.example.nfr.core;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.temporal.client.WorkflowClient;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

class FailureControlsTest {
  JdbcTemplate db;
  TransactionTemplate tx;
  AuditStore audit;
  RunStore runs;
  RunInput input;

  @BeforeEach
  void setup() {
    var ds =
        new DriverManagerDataSource(
            "jdbc:h2:mem:"
                + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "sa",
            "");
    new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__platform.sql"))
        .execute(ds);
    db = new JdbcTemplate(ds);
    tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
    audit = new AuditStore(db, tx);
    runs = new RunStore(db, tx, audit);
    input =
        new RunInput(
            "run",
            new Identity("acme", "a", Set.of("investigate")),
            "payment",
            "P123",
            "q",
            "v1",
            "v1",
            List.of(),
            List.of(),
            Limits.defaults());
    runs.submit(
        "run", input.identity(), "request-run", "payment", "AgentRun", input, input.limits());
  }

  @Test
  void exhaustedBudgetPreventsProviderCall() {
    db.update("update run_budget set token_limit=1");
    var count = new AtomicInteger();
    OneTurnModel model =
        (r, h, t) -> {
          count.incrementAndGet();
          return null;
        };
    var gateway = gateway(model, 100);
    try {
      assertThrows(Exhausted.class, () -> gateway.call(input, List.of(), "step", 1));
      assertEquals(0, count.get());
    } finally {
      gateway.close();
    }
  }

  @Test
  void timedOutModelRetainsReservationAndAuditsFailure() {
    OneTurnModel model =
        (r, h, t) -> {
          try {
            Thread.sleep(1000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          return new ModelReply("{}", List.of(), 1, 1, "fixture", "STOP", 1000);
        };
    var gateway = gateway(model, 20);
    try {
      assertThrows(RuntimeException.class, () -> gateway.call(input, List.of(), "slow", 1));
      assertTrue(
          db.queryForObject("select reserved_tokens from run_budget where run_id='run'", Long.class)
              > 0);
      assertTrue(
          audit.events("acme", "run").stream().anyMatch(e -> e.get("kind").equals("FAILURE")));
    } finally {
      gateway.close();
    }
  }

  @Test
  void completedModelStepIsReusedAfterAcknowledgementGap() {
    var count = new AtomicInteger();
    OneTurnModel model =
        (r, h, t) -> {
          count.incrementAndGet();
          return new ModelReply("{}", List.of(), 1, 1, "fixture", "STOP", 1);
        };
    var gateway = gateway(model, 500);
    try {
      gateway.call(input, List.of(), "same-step", 1);
      gateway.call(input, List.of(), "same-step", 2);
      assertEquals(1, count.get());
    } finally {
      gateway.close();
    }
  }

  @Test
  void failedDeliveryBecomesVisibleDeadLetter() {
    var client = mock(WorkflowClient.class);
    when(client.newUntypedWorkflowStub(anyString(), any(io.temporal.client.WorkflowOptions.class)))
        .thenThrow(new IllegalStateException("temporary"));
    var dispatcher = new OutboxDispatcher(db, client, "queue", new SimpleMeterRegistry());
    for (int i = 0; i < 10; i++) {
      db.update("update outbox set available_at=current_timestamp");
      dispatcher.dispatch();
    }
    assertEquals("DEAD", db.queryForObject("select state from outbox", String.class));
    assertEquals(10, db.queryForObject("select attempts from outbox", Integer.class));
  }

  @Test
  void auditFailureRollsBackRunAndOutboxTogether() {
    var failing = mock(AuditStore.class);
    doThrow(new IllegalStateException("audit unavailable"))
        .when(failing)
        .append(anyString(), anyString(), anyString(), anyString(), any());
    var store = new RunStore(db, tx, failing);
    var second =
        new RunInput(
            "other",
            input.identity(),
            "payment",
            "P123",
            "q",
            "v1",
            "v1",
            List.of(),
            List.of(),
            Limits.defaults());
    assertThrows(
        IllegalStateException.class,
        () ->
            store.submit(
                "other",
                input.identity(),
                "request-other",
                "payment",
                "AgentRun",
                second,
                second.limits()));
    assertEquals(0, db.queryForObject("select count(*) from runs where id='other'", Integer.class));
    assertEquals(
        0, db.queryForObject("select count(*) from outbox where run_id='other'", Integer.class));
  }

  private ModelGateway gateway(OneTurnModel model, long timeout) {
    return new ModelGateway(
        model,
        new ToolCatalog(List.of()),
        new BudgetLedger(db, tx),
        db,
        new LifecycleHooks(audit, ObservationRegistry.create()),
        new SimpleMeterRegistry(),
        5,
        timeout);
  }

  @Test
  void staleDispatcherCannotOverwriteNewLeaseResult() {
    var client = mock(WorkflowClient.class);
    when(client.newUntypedWorkflowStub(anyString(), any(io.temporal.client.WorkflowOptions.class)))
        .thenAnswer(
            invocation -> {
              db.update("update outbox set lease_token='new-owner',state='SENT'");
              throw new IllegalStateException("late failure from expired lease");
            });
    new OutboxDispatcher(db, client, "queue", new SimpleMeterRegistry()).dispatch();
    assertEquals("SENT", db.queryForObject("select state from outbox", String.class));
    assertEquals("new-owner", db.queryForObject("select lease_token from outbox", String.class));
  }
}
