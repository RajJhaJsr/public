package dev.copilot;

import static dev.copilot.Types.*;

import com.zaxxer.hikari.*;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration
public class AppConfig {
  record Models(
      Ports.Chat chat, Ports.Embeddings embeddings, Ports.Reranker reranker, Ports.Tokens tokens) {}

  @Bean
  Clock clock() {
    return Clock.systemUTC();
  }

  @Bean
  Db db(DataSource ds) {
    return new Db(ds);
  }

  @Bean
  Access access(Db db, Clock clock) {
    return new Access(db, clock);
  }

  @Bean
  Models models(Environment e, ObservationRegistry observation, MeterRegistry meters) {
    String mode = e.getProperty("copilot.mode", "live");
    boolean demo = Arrays.asList(e.getActiveProfiles()).contains("demo");
    if (mode.equals("fixture")) {
      require(
          demo && !Arrays.asList(e.getActiveProfiles()).contains("production"),
          "FIXTURE_FORBIDDEN");
      var m = new DemoModels();
      return new Models(m, m, m, m);
    }
    var c =
        new LiveModels.Config(
            e.getRequiredProperty("copilot.dmr-url"),
            e.getRequiredProperty("copilot.generator"),
            e.getRequiredProperty("copilot.judge"),
            e.getRequiredProperty("copilot.embedding"),
            e.getRequiredProperty("copilot.utilities-url"),
            e.getRequiredProperty("copilot.generator-digest"),
            e.getRequiredProperty("copilot.judge-digest"),
            e.getRequiredProperty("copilot.embedding-digest"),
            e.getProperty(
                "copilot.embedding-prefix",
                "Instruct: Retrieve operational policies and procedures relevant to the query\n"
                    + "Query: "));
    var m = new LiveModels(c, observation, meters);
    return new Models(m, m, m, m);
  }

  @Bean
  Knowledge knowledge(Db db, DataSource ds, Access access, Clock clock, Environment e) {
    Db writer = db;
    if (!e.getProperty("copilot.mode", "live").equals("fixture")) {
      var c = new HikariConfig();
      c.setJdbcUrl(e.getRequiredProperty("copilot.writer-url"));
      c.setUsername(e.getRequiredProperty("copilot.writer-user"));
      c.setPassword(e.getRequiredProperty("copilot.writer-password"));
      c.setMaximumPoolSize(2);
      c.setPoolName("ingestion-db");
      writer = new Db(new HikariDataSource(c));
    }
    return new Knowledge(db, writer, access, clock);
  }

  @Bean
  Readers readers(Environment e) {
    return new Readers(
        e.getProperty("copilot.docling-url", ""),
        e.getProperty("copilot.mode", "live").equals("fixture"));
  }

  @Bean
  Chunker chunker(Models m) {
    return new Chunker(m.tokens(), 600, 1500);
  }

  @Bean
  Ingestion ingestion(
      Db db,
      DataSource ds,
      Clock clock,
      Readers readers,
      Chunker chunker,
      Knowledge k,
      Models m,
      Access access)
      throws Exception {
    return new Ingestion(db, ds, clock, readers, chunker, k, m.embeddings(), access);
  }

  @Bean
  Retrieval retrieval(Knowledge k, Models m, Environment e) {
    return new Retrieval(
        k,
        m.embeddings(),
        m.reranker(),
        m.tokens(),
        e.getProperty("copilot.ann", Boolean.class, false));
  }

  @Bean
  Runs runs(Db db, Clock clock, Access access) {
    return new Runs(db, clock, access);
  }

  @Bean
  ModelService modelService(Models m, Runs runs, Knowledge k, ObservationRegistry observations) {
    return new ModelService(m.chat(), m.tokens(), runs, k, observations);
  }

  @Bean
  Reviews reviews(Runs r, Knowledge k, Environment e) {
    return new Reviews(r, k, e.getProperty("copilot.separate-reviewer", Boolean.class, true));
  }

  @Bean
  Release release(Runs r, Knowledge k, Environment e) {
    return new Release(
        r, k, e.getProperty("copilot.calibrated-auto-release", Boolean.class, false));
  }

  @Bean
  Workflow workflow(
      Runs r, Retrieval retrieval, Knowledge k, ModelService m, Reviews review, Release release) {
    return new Workflow(r, retrieval, k, m, review, release);
  }

  @Bean
  ApplicationRunner preflight(Db db, Access access, Environment e) {
    return args -> {
      boolean demo = e.getProperty("copilot.mode", "live").equals("fixture");
      if (demo) {
        for (String p : List.of("analyst", "reviewer", "admin", "restricted"))
          access.register("demo", p);
        return;
      }
      require(db.postgres, "POSTGRES_REQUIRED");
      var role =
          db.jdbc.queryForMap(
              "SELECT rolname,rolsuper,rolbypassrls FROM pg_roles WHERE rolname=current_user");
      require(
          !Boolean.TRUE.equals(role.get("rolsuper"))
              && !Boolean.TRUE.equals(role.get("rolbypassrls")),
          "UNSAFE_DATABASE_ROLE");
      require(
          db.jdbc.queryForObject(
                  "SELECT count(*) FROM pg_tables WHERE schemaname='public' AND"
                      + " tableowner=current_user",
                  Integer.class)
              == 0,
          "RUNTIME_MUST_NOT_OWN_TABLES");
      require(
          !db.jdbc.queryForObject(
              "SELECT pg_has_role(current_user,'copilot_ingest','member')", Boolean.class),
          "RETRIEVAL_ROLE_MUST_NOT_INGEST");
      require(
          db.jdbc.queryForObject(
                  "SELECT count(*) FROM pg_extension WHERE extname IN ('vector','pg_search')",
                  Integer.class)
              == 2,
          "SEARCH_EXTENSIONS_REQUIRED");
    };
  }
}
