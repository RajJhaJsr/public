package dev.copilot;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Opt-in, mandatory release lane. Never substitutes H2 for pgvector/BM25/RLS. */
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class PostgresExtensionTests {
  static PostgreSQLContainer<?> pg;

  @BeforeAll
  static void start() throws Exception {
    String image = System.getenv("PARADEDB_IMAGE");
    assertNotNull(image, "Set a validated ParadeDB image digest");
    assertTrue(image.contains("@sha256:"), "Use an immutable image digest");
    pg =
        new PostgreSQLContainer<>(
            DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"));
    pg.start();
    try (Connection c = pg.createConnection("");
        Statement s = c.createStatement()) {
      s.execute("CREATE EXTENSION IF NOT EXISTS vector");
      s.execute("CREATE EXTENSION IF NOT EXISTS pg_search");
      s.execute(
          "CREATE ROLE scope_reader LOGIN PASSWORD 'local-test-only' NOSUPERUSER NOBYPASSRLS");
      s.execute(
          "CREATE TABLE scope_doc(id bigint PRIMARY KEY,tenant text,body text,embedding"
              + " vector(3))");
      s.execute(
          "INSERT INTO scope_doc VALUES (1,'a','PAY-00127 approval settlement',"
              + " '[1,0,0]'),(2,'b','SECRET_CANARY PAY-00127 approval','[1,0,0]')");
      s.execute("CREATE INDEX scope_bm25 ON scope_doc USING paradedb(id,tenant,body)");
      s.execute("ALTER TABLE scope_doc ENABLE ROW LEVEL SECURITY");
      s.execute("ALTER TABLE scope_doc FORCE ROW LEVEL SECURITY");
      s.execute(
          "CREATE POLICY allowed ON scope_doc USING (tenant=current_setting('app.tenant',true))");
      s.execute("GRANT SELECT ON scope_doc TO scope_reader");
    }
  }

  private Connection reader() throws Exception {
    Connection c = DriverManager.getConnection(pg.getJdbcUrl(), "scope_reader", "local-test-only");
    c.setAutoCommit(false);
    try (Statement s = c.createStatement()) {
      s.execute("SET LOCAL app.tenant='a'");
    }
    return c;
  }

  @Test
  void bm25RlsDoesNotLeakRestrictedCanary() throws Exception {
    try (Connection c = reader();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT id,body,pdb.score(id) FROM scope_doc WHERE body ||| 'PAY-00127 approval'"
                    + " ORDER BY pdb.score(id) DESC")) {
      assertTrue(rs.next());
      assertEquals(1, rs.getInt(1));
      assertFalse(rs.getString(2).contains("SECRET_CANARY"));
      assertFalse(rs.next());
    }
  }

  @Test
  void exactVectorWithAclHasCorrectEligibleResult() throws Exception {
    try (Connection c = reader();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery("SELECT id FROM scope_doc ORDER BY embedding <=> '[1,0,0]'::vector")) {
      assertTrue(rs.next());
      assertEquals(1, rs.getInt(1));
      assertFalse(rs.next());
    }
  }

  @Test
  void pooledTransactionContextCannotBleedAfterCommit() throws Exception {
    try (Connection c = reader();
        Statement s = c.createStatement()) {
      c.commit();
      try (ResultSet rs = s.executeQuery("SELECT count(*) FROM scope_doc")) {
        rs.next();
        assertEquals(0, rs.getInt(1));
      }
    }
  }

  @AfterAll
  static void close() {
    if (pg != null) pg.stop();
  }
}
