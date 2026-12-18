package com.example.nfr.evaluation;

import com.example.nfr.core.Json;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.*;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.WorkerFactory;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

final class AppHarness implements AutoCloseable {
  static final String SECRET = "test-only-not-a-deployment-key-012345678901234567890123456789";
  final TestWorkflowEnvironment temporal;
  final ConfigurableApplicationContext context;
  final String base;
  final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

  AppHarness(Class<?> application, String... extra) {
    temporal = TestWorkflowEnvironment.newInstance();
    SpringApplication app = new SpringApplication(application);
    app.addInitializers(
        c ->
            c.getBeanFactory()
                .registerSingleton("testTemporalService", temporal.getWorkflowServiceStubs()));
    List<String> args =
        new ArrayList<>(
            List.of(
                "--spring.config.location=classpath:nfr-defaults.properties",
                "--spring.application.name=test",
                "--server.port=0",
                "--nfr.temporal.queue=test-" + UUID.randomUUID(),
                "--nfr.auth.secret=" + SECRET,
                "--spring.datasource.url=jdbc:h2:mem:"
                    + UUID.randomUUID()
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "--nfr.outbox.delay-ms=50",
                "--spring.ai.mcp.server.enabled=false",
                "--logging.level.root=ERROR",
                "--management.opentelemetry.tracing.export.otlp.enabled=false"));
    args.addAll(List.of(extra));
    var unique = new LinkedHashMap<String, String>();
    for (String argument : args) unique.put(argument.substring(0, argument.indexOf('=')), argument);
    context = app.run(unique.values().toArray(String[]::new));
    base = "http://localhost:" + context.getEnvironment().getProperty("local.server.port");
  }

  static String token(String tenant, String subject, String scopes) {
    try {
      var claims =
          new JWTClaimsSet.Builder()
              .issuer("nfr-local")
              .audience("nfr-platform")
              .subject(subject)
              .claim("tenant", tenant)
              .claim("scope", scopes)
              .issueTime(new Date())
              .expirationTime(new Date(System.currentTimeMillis() + 3600000))
              .build();
      var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
      jwt.sign(new MACSigner(SECRET));
      return jwt.serialize();
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  HttpResponse<String> request(String method, String path, String token, Object body, String key)
      throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(base + path))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json");
    if (token != null) request.header("Authorization", "Bearer " + token);
    if (key != null) request.header("Idempotency-Key", key);
    return http.send(
        request
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(Json.write(body)))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  Map<String, Object> waitFor(String id, String token, String... states) throws Exception {
    long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    String last = "";
    while (System.nanoTime() < end) {
      var response = request("GET", "/api/runs/" + id, token, null, null);
      last = response.body();
      Map<String, Object> row = Json.read(last, Map.class);
      if (Set.of(states).contains(String.valueOf(row.get("status")))) return row;
      Thread.sleep(30);
    }
    throw new AssertionError("Expected " + Arrays.toString(states) + " but got " + last);
  }

  @Override
  public void close() {
    context
        .getBeanProvider(WorkerFactory.class)
        .ifAvailable(
            f -> {
              f.shutdown();
              f.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
            });
    context.close();
    temporal.close();
  }
}
