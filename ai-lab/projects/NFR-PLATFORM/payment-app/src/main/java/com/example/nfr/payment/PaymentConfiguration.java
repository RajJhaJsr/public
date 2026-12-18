package com.example.nfr.payment;

import com.example.nfr.core.*;
import io.temporal.worker.*;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

@Configuration(proxyBeanMethods = false)
public class PaymentConfiguration {
  @Bean
  ToolCallbackProvider paymentCallbacks(PaymentTools tools) {
    return MethodToolCallbackProvider.builder().toolObjects(tools).build();
  }

  @Bean
  @ConditionalOnProperty(name = "nfr.worker.enabled", havingValue = "true", matchIfMissing = true)
  ApplicationRunner paymentWorker(
      WorkerFactory factory,
      AgentActivitiesImpl activities,
      @Value("${nfr.temporal.queue}") String queue) {
    return args -> {
      var worker =
          factory.newWorker(
              queue,
              WorkerOptions.newBuilder()
                  .setMaxConcurrentActivityExecutionSize(12)
                  .setMaxConcurrentWorkflowTaskExecutionSize(8)
                  .setMaxWorkerActivitiesPerSecond(20)
                  .build());
      worker.registerWorkflowImplementationTypes(AgentWorkflowImpl.class);
      worker.registerActivitiesImplementations(activities);
      factory.start();
    };
  }

  @Bean
  @ConditionalOnProperty(name = "nfr.fixtures.enabled", havingValue = "true")
  ApplicationRunner seed(JdbcTemplate db, KnowledgeStore knowledge) {
    return args -> {
      for (String tenant : new String[] {"acme", "other"}) {
        for (String id : new String[] {"P123", "P124"})
          if (db.queryForObject(
                  "select count(*) from payments where tenant=? and id=?",
                  Integer.class,
                  tenant,
                  id)
              == 0)
            db.update(
                "insert into payments(tenant,id,version,status,amount_cents,currency)"
                    + " values(?,?,1,?,12500,'USD')",
                tenant,
                id,
                id.equals("P123") ? "DUPLICATE" : "PENDING");
        knowledge.ingest(
            tenant,
            "payment-policy",
            "v1",
            "investigate",
            "Refund policy: only a verified duplicate payment up to 50000 cents is eligible for"
                + " this demo. An independent reviewer must approve the exact proposal. Revalidate"
                + " the payment version before execution. Pending settlements require an"
                + " investigation trace, not an automatic refund.");
      }
    };
  }
}
