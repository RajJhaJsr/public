package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import io.micrometer.core.instrument.MeterRegistry;
import io.temporal.api.enums.v1.WorkflowIdReusePolicy;
import io.temporal.client.*;
import java.sql.Timestamp;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "nfr.worker.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxDispatcher {
  private final JdbcTemplate db;
  private final WorkflowClient client;
  private final String queue;
  private final MeterRegistry metrics;

  public OutboxDispatcher(
      JdbcTemplate db,
      WorkflowClient client,
      @Value("${nfr.temporal.queue}") String queue,
      MeterRegistry metrics) {
    this.db = db;
    this.client = client;
    this.queue = queue;
    this.metrics = metrics;
  }

  @Scheduled(fixedDelayString = "${nfr.outbox.delay-ms:500}")
  public void dispatch() {
    for (var row :
        db.queryForList(
            "select * from outbox where (state='NEW' and available_at<=current_timestamp) or"
                + " (state='LEASED' and lease_until<current_timestamp) order by available_at limit"
                + " 20")) {
      String id = row.get("id").toString(), run = row.get("run_id").toString();
      long now =
          db.queryForObject("select current_timestamp", (r, n) -> r.getTimestamp(1).getTime());
      String lease = java.util.UUID.randomUUID().toString();
      if (db.update(
              "update outbox set state='LEASED',lease_until=?,lease_token=?,attempts=attempts+1"
                  + " where id=? and ((state='NEW' and available_at<=current_timestamp) or"
                  + " (state='LEASED' and lease_until<current_timestamp))",
              new Timestamp(now + 60000),
              lease,
              id)
          != 1) continue;
      int claimedAttempt =
          db.queryForObject("select attempts from outbox where id=?", Integer.class, id);
      try (var trace = TraceHeaders.restore((String) row.get("trace_context"))) {
        switch (row.get("kind").toString()) {
          case "START" -> {
            var command = Json.read(row.get("payload").toString(), StartCommand.class);
            var options =
                WorkflowOptions.newBuilder()
                    .setWorkflowId(run)
                    .setTaskQueue(queue)
                    .setWorkflowExecutionTimeout(Duration.ofDays(2))
                    .setWorkflowIdReusePolicy(
                        WorkflowIdReusePolicy.WORKFLOW_ID_REUSE_POLICY_REJECT_DUPLICATE)
                    .build();
            try {
              client
                  .newUntypedWorkflowStub(command.workflowType(), options)
                  .start(Json.read(command.input(), Object.class));
            } catch (WorkflowExecutionAlreadyStarted alreadyStarted) {
              /* Delivery replay, not a second workflow. */
            }
          }
          case "APPROVE" -> {
            var c = Json.read(row.get("payload").toString(), ApprovalCommand.class);
            client.newUntypedWorkflowStub(run).signal("approve", c.approval());
          }
          case "CANCEL" -> client.newUntypedWorkflowStub(run).cancel();
          default -> throw new IllegalStateException("UNSUPPORTED_COMMAND");
        }
        db.update(
            "update outbox set state='SENT',last_error=null where id=? and lease_token=?",
            id,
            lease);
        metrics.counter("nfr.outbox.deliveries", "result", "sent").increment();
      } catch (Exception e) {
        int attempts = claimedAttempt;
        db.update(
            "update outbox set state=?,available_at=?,last_error=? where id=? and lease_token=?",
            attempts >= 10 ? "DEAD" : "NEW",
            new Timestamp(now + Math.min(60000, 1000L << Math.min(attempts, 6))),
            e.getClass().getSimpleName(),
            id,
            lease);
        metrics
            .counter("nfr.outbox.deliveries", "result", attempts >= 10 ? "dead" : "retry")
            .increment();
      }
    }
  }
}
