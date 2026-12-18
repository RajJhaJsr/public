package com.example.nfr.evaluation;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import com.example.nfr.core.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

/** Opt-in real PostgreSQL test; CI provisions an isolated database. Never point at production. */
@EnabledIfSystemProperty(named = "nfr.postgres.tests", matches = "true")
class PostgresITTest {
  @Test
  void migrationTransactionsAndAuditOnPostgres() {
    String url =
        System.getProperty("nfr.postgres.url", "jdbc:postgresql://localhost:5432/nfr_test");
    String user = System.getenv().getOrDefault("NFR_TEST_DB_USER", "nfr");
    String password = System.getenv().getOrDefault("NFR_TEST_DB_PASSWORD", "");
    var admin = new JdbcTemplate(new DriverManagerDataSource(url, user, password));
    String schema = "nfr_test_" + UUID.randomUUID().toString().replace("-", "");
    admin.execute("create schema " + schema);
    try {
      var source =
          new DriverManagerDataSource(
              url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, user, password);
      new ResourceDatabasePopulator(new ClassPathResource("db/migration/V1__platform.sql"))
          .execute(source);
      var db = new JdbcTemplate(source);
      var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
      var audit = new AuditStore(db, tx);
      var store = new RunStore(db, tx, audit);
      var who = new Identity("acme", "a", Set.of("investigate"));
      var input =
          new RunInput(
              "r",
              who,
              "payment",
              "P123",
              "q",
              "v1",
              "v1",
              List.of(),
              List.of(),
              Limits.defaults());
      store.submit("r", who, "postgres-key", "payment", "AgentRun", input, input.limits());
      new BudgetLedger(db, tx).reserve("r", "attempt", 100, 500);
      assertTrue(audit.verify("acme", "r"));
      assertEquals(1, db.queryForObject("select count(*) from outbox", Integer.class));
    } finally {
      admin.execute("drop schema " + schema + " cascade");
    }
  }
}
