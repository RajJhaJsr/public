package com.example.nfr.review;

import com.example.nfr.core.*;
import io.temporal.worker.*;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
public class ReviewConfiguration {
  @Bean
  ToolCallbackProvider reviewCallbacks(ReviewTools tools) {
    return MethodToolCallbackProvider.builder().toolObjects(tools).build();
  }

  @Bean
  @ConditionalOnProperty(name = "nfr.worker.enabled", havingValue = "true", matchIfMissing = true)
  ApplicationRunner reviewWorker(
      WorkerFactory factory,
      AgentActivitiesImpl agents,
      ReviewActivitiesImpl reviews,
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
      worker.registerWorkflowImplementationTypes(AgentWorkflowImpl.class, ReviewWorkflowImpl.class);
      worker.registerActivitiesImplementations(agents, reviews);
      factory.start();
    };
  }

  @Bean
  @ConditionalOnProperty(name = "nfr.fixtures.enabled", havingValue = "true")
  ApplicationRunner reviewSeed(KnowledgeStore knowledge) {
    return args -> {
      for (String tenant : new String[] {"acme", "other"})
        knowledge.ingest(
            tenant,
            "contract-policy",
            "v1",
            "review",
            "Contract policy: flag unlimited liability; require an explicit personal-data purpose"
                + " and retention period; flag absent service-level commitments. Cite the relevant"
                + " section. Procurement reviewers make the final business decision.");
    };
  }
}
