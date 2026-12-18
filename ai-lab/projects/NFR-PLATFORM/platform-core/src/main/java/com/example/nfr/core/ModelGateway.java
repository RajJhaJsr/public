package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.github.resilience4j.circuitbreaker.*;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ModelGateway {
  private final OneTurnModel model;
  private final ToolCatalog tools;
  private final BudgetLedger budget;
  private final JdbcTemplate db;
  private final LifecycleHooks hooks;
  private final MeterRegistry metrics;
  private final long rate;
  private final long timeoutMillis;
  private final ThreadPoolExecutor pool =
      new ThreadPoolExecutor(
          4,
          4,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(4),
          new ThreadPoolExecutor.AbortPolicy());
  private final CircuitBreaker breaker =
      CircuitBreaker.of(
          "model",
          CircuitBreakerConfig.custom()
              .slidingWindowSize(10)
              .minimumNumberOfCalls(5)
              .failureRateThreshold(50)
              .waitDurationInOpenState(java.time.Duration.ofSeconds(20))
              .build());

  public ModelGateway(
      OneTurnModel model,
      ToolCatalog tools,
      BudgetLedger budget,
      JdbcTemplate db,
      LifecycleHooks hooks,
      MeterRegistry metrics,
      @Value("${nfr.model.micro-usd-per-token:5}") long rate,
      @Value("${nfr.model.timeout-ms:20000}") long timeoutMillis) {
    this.model = model;
    this.tools = tools;
    this.budget = budget;
    this.db = db;
    this.hooks = hooks;
    this.metrics = metrics;
    this.rate = rate;
    this.timeoutMillis = timeoutMillis;
  }

  public ModelReply call(RunInput run, List<Turn> history, String step, int attempt) {
    List<Turn> window = ContextWindow.compact(history, 12000);
    String inputHash = Json.hash(Json.write(run) + Json.write(window));
    var previous = db.queryForList("select input_hash,payload from model_results where id=?", step);
    if (!previous.isEmpty()) {
      if (!inputHash.equals(previous.get(0).get("input_hash")))
        throw new Conflict("STEP_INPUT_CHANGED");
      return Json.read(previous.get(0).get("payload").toString(), ModelReply.class);
    }
    String budgetRun = run.runId().split("--unit--")[0], reservation = step + ":attempt:" + attempt;
    // UTF-8 bytes plus schema/system allowance conservatively reserve for this supported prompt
    // format.
    int reserved =
        (Json.write(window) + Json.write(run.evidence()) + run.question())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8)
                .length
            + 4096;
    budget.reserve(budgetRun, reservation, reserved, Math.multiplyExact(reserved, rate));
    var observation = hooks.beforeModel(run, step + ":" + attempt);
    try (var scope = observation.openScope()) {
      var parent = io.opentelemetry.context.Context.current();
      Future<ModelReply> future =
          pool.submit(
              () -> {
                try (var threadScope = parent.makeCurrent()) {
                  return breaker.executeCallable(
                      () -> model.call(run, window, tools.allowed(run.domain())));
                }
              });
      ModelReply response;
      try {
        response = future.get(timeoutMillis, TimeUnit.MILLISECONDS);
      } catch (TimeoutException e) {
        future.cancel(true);
        pool.purge();
        throw new RuntimeException("MODEL_TIMEOUT", e);
      } catch (InterruptedException e) {
        future.cancel(true);
        Thread.currentThread().interrupt();
        throw new RuntimeException("MODEL_INTERRUPTED", e);
      }
      if (response.text().length() > 32000 || response.calls().size() > 4)
        throw new Invalid("MODEL_RESPONSE_LIMIT");
      hooks.afterModel(run, step + ":" + attempt, response);
      long used =
          response.inputTokens() < 0 || response.outputTokens() < 0
              ? -1
              : (long) response.inputTokens() + response.outputTokens();
      budget.settle(reservation, used, used < 0 ? -1 : Math.multiplyExact(used, rate));
      try {
        db.update(
            "insert into model_results(id,input_hash,payload) values(?,?,?)",
            step,
            inputHash,
            Json.write(response));
      } catch (org.springframework.dao.DuplicateKeyException race) {
        return Json.read(
            db.queryForObject("select payload from model_results where id=?", String.class, step),
            ModelReply.class);
      }
      metrics.counter("nfr.model.tokens", "domain", run.domain()).increment(Math.max(0, used));
      return response;
    } catch (RuntimeException e) {
      observation.error(e);
      hooks.onFailure(run, step + ":" + attempt, e);
      throw e;
    } catch (Exception e) {
      observation.error(e);
      hooks.onFailure(run, step + ":" + attempt, e);
      throw new RuntimeException("MODEL_FAILURE", e);
    } finally {
      observation.stop();
    }
  }

  @PreDestroy
  public void close() {
    pool.shutdownNow();
  }
}
