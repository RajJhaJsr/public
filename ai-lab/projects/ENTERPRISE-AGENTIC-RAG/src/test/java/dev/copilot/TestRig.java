package dev.copilot;

import static dev.copilot.Types.*;

import io.micrometer.observation.ObservationRegistry;
import java.time.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

final class TestRig implements AutoCloseable {
  static final Actor ADMIN =
      new Actor("demo", "admin", Set.of("ADMIN", "INGEST", "APPROVER", "REVIEWER", "ANALYST"));
  static final Actor ANALYST = new Actor("demo", "analyst", Set.of("ANALYST"));
  static final Actor REVIEWER = new Actor("demo", "reviewer", Set.of("REVIEWER", "ANALYST"));
  static final String SOURCE =
      """
      # ACH Intake
      ## Restart controls
      ACH-INTAKE is operated by the Operations team.

      Restart requires Operations Lead approval.

      Do not restart during active settlement processing.

      Input consumption must be paused before restart.

      The main risk is duplicate processing after restart.

      Rollback conditions require a failed reconciliation check.

      Verify rollback test evidence before proposing a change.
      """;

  static Task qa() {
    return new Task(
        TaskType.PROCEDURE_QA,
        "What approval, restrictions and prerequisites apply to ACH-INTAKE restart?",
        "ACH-INTAKE",
        null,
        List.of());
  }

  static final class MutableClock extends Clock {
    long now = 1793116800000L;

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId z) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(now);
    }

    @Override
    public long millis() {
      return now;
    }

    void advance(long ms) {
      now += ms;
    }
  }

  final MutableClock clock = new MutableClock();
  final Db db;
  final Access access;
  final Knowledge knowledge;
  final DemoModels demo = new DemoModels();
  final Ingestion ingestion;
  final Retrieval retrieval;
  final Runs runs;
  final Reviews reviews;
  final Release release;
  final Workflow workflow;

  TestRig() throws Exception {
    this(null);
  }

  TestRig(Ports.Chat custom) throws Exception {
    this(custom, null);
  }

  TestRig(Ports.Chat custom, Ports.Reranker customRanker) throws Exception {
    var ds =
        new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=3000", "sa", "");
    Flyway.configure()
        .dataSource(ds)
        .locations("classpath:db/migration", "classpath:db/h2")
        .load()
        .migrate();
    db = new Db(ds);
    access = new Access(db, clock);
    for (String p : List.of("admin", "analyst", "reviewer", "restricted"))
      access.register("demo", p);
    access.register("other", "analyst");
    knowledge = new Knowledge(db, db, access, clock);
    ingestion =
        new Ingestion(
            db,
            ds,
            clock,
            new Readers("", true),
            new Chunker(demo, 600, 1500),
            knowledge,
            demo,
            access);
    retrieval =
        new Retrieval(knowledge, demo, customRanker == null ? demo : customRanker, demo, false);
    runs = new Runs(db, clock, access);
    reviews = new Reviews(runs, knowledge, true);
    release = new Release(runs, knowledge, true);
    var models =
        new ModelService(
            custom == null ? demo : custom, demo, runs, knowledge, ObservationRegistry.NOOP);
    workflow = new Workflow(runs, retrieval, knowledge, models, reviews, release);
  }

  String seed() {
    return seed("runbook", "v4", SOURCE, List.of("admin", "analyst", "reviewer"));
  }

  String seed(String source, String version, String text, List<String> readers) {
    var request =
        new IngestRequest(
            source,
            version,
            "ACH Intake Runbook",
            "ACH-INTAKE",
            source + ".md",
            Base64.getEncoder()
                .encodeToString(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
            readers,
            0,
            true);
    var status = ingestion.submit(ADMIN, request);
    ingestion.launch(status.id());
    var done = ingestion.status(ADMIN, status.id());
    org.junit.jupiter.api.Assertions.assertEquals("ACTIVE", done.state());
    return done.versionId();
  }

  Runs.Run submit(Task task) {
    return runs.submit(ANALYST, UUID.randomUUID().toString(), task, demo.mode());
  }

  Runs.Run drive(String id) {
    for (int i = 0; i < 80; i++) {
      var r = runs.get(id);
      if (r.state().terminal() || r.state().waiting()) return r;
      workflow.tick(id, "worker");
    }
    throw new AssertionError("Workflow did not stop");
  }

  @Override
  public void close() {
    ingestion.close();
    retrieval.close();
  }
}
