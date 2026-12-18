package com.example.nfr.core;

import io.temporal.api.common.v1.WorkflowExecution;
import io.temporal.api.enums.v1.WorkflowExecutionStatus;
import io.temporal.api.workflowservice.v1.DescribeWorkflowExecutionRequest;
import io.temporal.client.WorkflowClient;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Repair DB projections if a server-side timeout/termination bypasses workflow cleanup. */
@Component
@ConditionalOnProperty(name = "nfr.worker.enabled", havingValue = "true", matchIfMissing = true)
public class WorkflowReconciler {
  private final JdbcTemplate db;
  private final WorkflowClient client;
  private final RunStore runs;

  public WorkflowReconciler(JdbcTemplate db, WorkflowClient client, RunStore runs) {
    this.db = db;
    this.client = client;
    this.runs = runs;
  }

  @Scheduled(initialDelay = 60000, fixedDelay = 60000)
  public void reconcile() {
    for (var row :
        db.queryForList(
            "select id,status from runs where status in"
                + " ('RUNNING','WAITING_FOR_APPROVAL','EXECUTING') order by updated_at limit 20")) {
      String id = row.get("id").toString();
      try {
        var request =
            DescribeWorkflowExecutionRequest.newBuilder()
                .setNamespace(client.getOptions().getNamespace())
                .setExecution(WorkflowExecution.newBuilder().setWorkflowId(id))
                .build();
        var status =
            client
                .getWorkflowServiceStubs()
                .blockingStub()
                .withDeadlineAfter(3, TimeUnit.SECONDS)
                .describeWorkflowExecution(request)
                .getWorkflowExecutionInfo()
                .getStatus();
        if (status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TIMED_OUT)
          runs.state(id, "EXPIRED", Map.of("reason", "SERVER_TIMEOUT"), null);
        else if (status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_CANCELED
            || status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_TERMINATED)
          runs.state(id, "CANCELLED", Map.of("reason", status.name()), null);
        else if (status == WorkflowExecutionStatus.WORKFLOW_EXECUTION_STATUS_FAILED)
          runs.state(id, "FAILED", Map.of("reason", "WORKFLOW_FAILED"), null);
      } catch (io.grpc.StatusRuntimeException unavailable) {
        /* Preserve state; never infer completion from a failed query. */
      }
    }
    db.update("delete from request_rate where expires_at<current_timestamp");
  }
}
