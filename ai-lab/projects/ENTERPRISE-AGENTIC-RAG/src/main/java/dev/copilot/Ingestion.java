package dev.copilot;

import static dev.copilot.Types.*;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import javax.sql.DataSource;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.support.TaskExecutorJobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.repository.support.JdbcJobRepositoryFactoryBean;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.interceptor.DefaultTransactionAttribute;

public final class Ingestion implements AutoCloseable {
  private final Db db;
  private final Clock clock;
  private final Readers readers;
  private final Chunker chunker;
  private final Knowledge knowledge;
  private final Ports.Embeddings embeddings;
  private final Access access;
  private final TaskExecutorJobLauncher launcher;
  private final Job job;
  private final ExecutorService pool = Executors.newSingleThreadExecutor();

  public Ingestion(
      Db db,
      DataSource dataSource,
      Clock clock,
      Readers readers,
      Chunker chunker,
      Knowledge knowledge,
      Ports.Embeddings embeddings,
      Access access)
      throws Exception {
    this.db = db;
    this.clock = clock;
    this.readers = readers;
    this.chunker = chunker;
    this.knowledge = knowledge;
    this.embeddings = embeddings;
    this.access = access;
    var tx = new DataSourceTransactionManager(dataSource);
    var factory = new JdbcJobRepositoryFactoryBean();
    factory.setDataSource(dataSource);
    factory.setTransactionManager(tx);
    factory.afterPropertiesSet();
    JobRepository repo = factory.getObject();
    launcher = new TaskExecutorJobLauncher();
    launcher.setJobRepository(repo);
    launcher.afterPropertiesSet();
    var noOuterTransaction =
        new DefaultTransactionAttribute(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    var parse =
        new StepBuilder("parse", repo)
            .tasklet(
                (c, ctx) -> {
                  String id = (String) ctx.getStepContext().getJobParameters().get("ingestionId");
                  parse(id);
                  return RepeatStatus.FINISHED;
                },
                tx)
            .transactionAttribute(noOuterTransaction)
            .build();
    var index =
        new StepBuilder("index", repo)
            .tasklet(
                (c, ctx) -> {
                  index((String) ctx.getStepContext().getJobParameters().get("ingestionId"));
                  return RepeatStatus.FINISHED;
                },
                tx)
            .transactionAttribute(noOuterTransaction)
            .build();
    var publish =
        new StepBuilder("activate", repo)
            .tasklet(
                (c, ctx) -> {
                  activate((String) ctx.getStepContext().getJobParameters().get("ingestionId"));
                  return RepeatStatus.FINISHED;
                },
                tx)
            .transactionAttribute(noOuterTransaction)
            .build();
    job =
        new JobBuilder("knowledge-ingestion", repo).start(parse).next(index).next(publish).build();
  }

  public IngestStatus submit(Actor a, IngestRequest request) {
    require(a.has("INGEST") && a.has("APPROVER"), "ACCESS_DENIED");
    access.scope(a);
    text(request.sourceId(), 120, "SOURCE_ID");
    text(request.version(), 40, "VERSION");
    text(request.title(), 300, "TITLE");
    text(request.serviceId(), 80, "SERVICE");
    text(request.contentBase64(), 14000000, "SOURCE_SIZE");
    require(
        request.readers() != null
            && !request.readers().isEmpty()
            && request.readers().size() <= 100,
        "READERS_REQUIRED");
    String hash = Json.hash(request), id = Json.hash(List.of(a.tenant(), hash));
    db.tx(
        () -> {
          db.jdbc.queryForObject(
              "SELECT epoch FROM tenant_policy WHERE tenant=? FOR UPDATE", Long.class, a.tenant());
          if (db.jdbc.queryForObject(
                  "SELECT count(*) FROM ingestion_job WHERE id=?", Integer.class, id)
              == 0)
            db.jdbc.update(
                "INSERT INTO"
                    + " ingestion_job(id,tenant,principal,request_hash,request_body,state,created_at,updated_at)"
                    + " VALUES (?,?,?,?,?,'DISCOVERED',?,?)",
                id,
                a.tenant(),
                a.principal(),
                hash,
                Json.write(request),
                clock.millis(),
                clock.millis());
          return null;
        });
    return status(a, id);
  }

  public IngestStatus status(Actor a, String id) {
    var r = row(id);
    require(
        r.get("tenant").equals(a.tenant())
            && (r.get("principal").equals(a.principal()) || a.has("INGEST")),
        "NOT_FOUND");
    return new IngestStatus(
        id,
        (String) r.get("state"),
        (String) r.get("version_id"),
        (String) r.get("reason"),
        ((Number) r.get("chunks")).intValue());
  }

  private Map<String, Object> row(String id) {
    var rows = db.jdbc.queryForList("SELECT * FROM ingestion_job WHERE id=?", id);
    require(rows.size() == 1, "NOT_FOUND");
    return rows.getFirst();
  }

  private Actor actor(Map<String, Object> r) {
    return new Actor(
        (String) r.get("tenant"), (String) r.get("principal"), Set.of("INGEST", "APPROVER"));
  }

  private IngestRequest request(Map<String, Object> r) {
    return Json.read((String) r.get("request_body"), IngestRequest.class);
  }

  public void launch(String id) {
    try {
      var execution =
          launcher.run(
              job,
              new JobParametersBuilder()
                  .addString("ingestionId", id)
                  .addString("dispatch", UUID.randomUUID().toString())
                  .toJobParameters());
      if (execution.getStatus().isUnsuccessful())
        db.jdbc.update(
            "UPDATE ingestion_job SET"
                + " state='QUARANTINED',reason='INGESTION_STEP_FAILED',updated_at=? WHERE id=?",
            clock.millis(),
            id);
    } catch (Exception ex) {
      db.jdbc.update(
          "UPDATE ingestion_job SET state='FAILED',reason='BATCH_LAUNCH_FAILED',updated_at=? WHERE"
              + " id=?",
          clock.millis(),
          id);
    }
  }

  public void dispatch() {
    var ids =
        db.jdbc.queryForList(
            "SELECT id FROM ingestion_job WHERE state='DISCOVERED' ORDER BY created_at LIMIT 1",
            String.class);
    for (String id : ids)
      if (db.jdbc.update(
              "UPDATE ingestion_job SET state='VALIDATING',updated_at=? WHERE id=? AND"
                  + " state='DISCOVERED'",
              clock.millis(),
              id)
          == 1) pool.submit(() -> launch(id));
  }

  public void retry(Actor a, String id) {
    require(a.has("INGEST"), "ACCESS_DENIED");
    status(a, id);
    require(
        db.jdbc.update(
                "UPDATE ingestion_job SET state='DISCOVERED',reason=NULL,updated_at=? WHERE id=?"
                    + " AND (state IN ('FAILED','QUARANTINED') OR updated_at<?)",
                clock.millis(),
                id,
                clock.millis() - 3600000)
            == 1,
        "INGESTION_ACTIVE");
  }

  private void parse(String id) {
    var r = row(id);
    access.enabled((String) r.get("tenant"), (String) r.get("principal"));
    if (r.get("parsed_body") != null) return;
    IngestRequest req = request(r);
    db.jdbc.update(
        "UPDATE ingestion_job SET state='PARSING',updated_at=? WHERE id=?", clock.millis(), id);
    Parsed parsed = readers.read(req.fileName(), Base64.getDecoder().decode(req.contentBase64()));
    db.jdbc.update(
        "UPDATE ingestion_job SET parsed_body=?,state='PARSED',updated_at=? WHERE id=?",
        Json.write(parsed),
        clock.millis(),
        id);
  }

  private void index(String id) {
    var r = row(id);
    if (r.get("version_id") != null) return;
    Actor a = actor(r);
    IngestRequest req = request(r);
    Parsed parsed = Json.read((String) r.get("parsed_body"), Parsed.class);
    String vid = knowledge.versionId(a.tenant(), req, parsed.sourceHash(), embeddings.contract());
    var chunks = chunker.chunk(a.tenant(), vid, req.title(), parsed);
    require(chunks.children().size() <= 1000, "INGESTION_CHUNK_LIMIT");
    db.jdbc.update(
        "UPDATE ingestion_job SET state='EMBEDDING',updated_at=? WHERE id=?", clock.millis(), id);
    Map<String, float[]> vectors = new LinkedHashMap<>();
    for (Chunk c : chunks.children()) {
      require(
          clock.millis() - ((Number) r.get("created_at")).longValue() < 3600000,
          "INGESTION_DEADLINE");
      float[] v = embeddings.embed(c.searchText(), false);
      Retrieval.vector(v, embeddings.dimensions());
      vectors.put(c.id(), v);
    }
    knowledge.stage(a, req, parsed, chunks, vectors, embeddings.contract(), vid);
    db.jdbc.update(
        "UPDATE ingestion_job SET version_id=?,chunks=?,state='STAGED',updated_at=? WHERE id=?",
        vid,
        chunks.children().size(),
        clock.millis(),
        id);
  }

  private void activate(String id) {
    var r = row(id);
    knowledge.activate(actor(r), request(r), (String) r.get("version_id"));
    db.jdbc.update(
        "UPDATE ingestion_job SET state='ACTIVE',updated_at=? WHERE id=?", clock.millis(), id);
  }

  @Override
  public void close() {
    pool.shutdown();
  }
}
