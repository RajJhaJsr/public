package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/** Full application migrations and runtime grants, with real PostgreSQL search and fixture AI. */
@EnabledIfEnvironmentVariable(named = "RUN_POSTGRES_TESTS", matches = "true")
class PostgresApplicationTests {
  @Test
  void fullMigrationsIngestionRetrievalAndRelease() throws Exception {
    String image = System.getenv("PARADEDB_IMAGE");
    assertNotNull(image);
    assertTrue(image.contains("@sha256:"));
    try (var pg =
        new PostgreSQLContainer<>(
            DockerImageName.parse(image).asCompatibleSubstituteFor("postgres"))) {
      pg.start();
      try (var c = pg.createConnection("");
          var s = c.createStatement()) {
        for (String role : List.of("copilot_owner", "copilot_app", "copilot_ingest"))
          s.execute(
              "CREATE ROLE " + role + " LOGIN PASSWORD 'local-test-only' NOSUPERUSER NOBYPASSRLS");
        s.execute("CREATE EXTENSION IF NOT EXISTS vector");
        s.execute("CREATE EXTENSION IF NOT EXISTS pg_search");
        s.execute("ALTER SCHEMA public OWNER TO copilot_owner");
        s.execute("GRANT USAGE ON SCHEMA public TO copilot_app,copilot_ingest");
      }
      Flyway.configure()
          .dataSource(pg.getJdbcUrl(), "copilot_owner", "local-test-only")
          .locations("classpath:db/migration", "classpath:db/postgresql")
          .load()
          .migrate();
      var ds = new DriverManagerDataSource(pg.getJdbcUrl(), "copilot_app", "local-test-only");
      Db db = new Db(ds),
          writer =
              new Db(
                  new DriverManagerDataSource(
                      pg.getJdbcUrl(), "copilot_ingest", "local-test-only"));
      Clock clock = Clock.systemUTC();
      Access access = new Access(db, clock);
      for (String p : List.of("admin", "analyst", "reviewer", "restricted"))
        access.register("demo", p);
      Knowledge knowledge = new Knowledge(db, writer, access, clock);
      DemoModels demo = new DemoModels();
      Ports.Embeddings vectors =
          new Ports.Embeddings() {
            public int dimensions() {
              return 1024;
            }

            public String contract() {
              return "fixture-1024-extension-test";
            }

            public float[] embed(String text, boolean query) {
              return Arrays.copyOf(demo.embed(text, query), 1024);
            }
          };
      try (var ingestion =
              new Ingestion(
                  db,
                  ds,
                  clock,
                  new Readers("", true),
                  new Chunker(demo, 600, 1500),
                  knowledge,
                  vectors,
                  access);
          var retrieval = new Retrieval(knowledge, vectors, demo, demo, false)) {
        var request =
            new IngestRequest(
                "runbook",
                "v4",
                "ACH Intake",
                "ACH-INTAKE",
                "runbook.md",
                Base64.getEncoder().encodeToString(TestRig.SOURCE.getBytes()),
                List.of("admin", "analyst", "reviewer"),
                0,
                true);
        var job = ingestion.submit(TestRig.ADMIN, request);
        ingestion.launch(job.id());
        assertEquals("ACTIVE", ingestion.status(TestRig.ADMIN, job.id()).state());
        Runs runs = new Runs(db, clock, access);
        Release release = new Release(runs, knowledge, true);
        Workflow workflow =
            new Workflow(
                runs,
                retrieval,
                knowledge,
                new ModelService(demo, demo, runs, knowledge, ObservationRegistry.NOOP),
                new Reviews(runs, knowledge, true),
                release);
        var run = runs.submit(TestRig.ANALYST, "pg-complete", TestRig.qa(), demo.mode());
        for (int i = 0; i < 50 && !runs.get(run.id()).state().terminal(); i++)
          workflow.tick(run.id(), "pg-worker");
        assertEquals(State.COMPLETED, runs.get(run.id()).state(), runs.get(run.id()).reason());
        assertTrue(
            release.read(TestRig.ANALYST, run.id()).orElseThrow().text().contains("settlement"));
        assertEquals(
            1, db.jdbc.queryForObject("SELECT count(*) FROM release_record", Integer.class));
        assertEquals(
            0,
            db.jdbc.queryForObject("SELECT count(*) FROM chunk", Integer.class),
            "no transaction scope must see no source rows");
      }
    }
  }
}
