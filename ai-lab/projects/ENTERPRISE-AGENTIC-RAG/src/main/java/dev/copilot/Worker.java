package dev.copilot;

import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public final class Worker {
  private final Runs runs;
  private final Workflow workflow;
  private final Ingestion ingestion;
  private final boolean enabled;
  private final ThreadPoolExecutor pool =
      new ThreadPoolExecutor(
          2,
          2,
          0,
          TimeUnit.SECONDS,
          new ArrayBlockingQueue<>(4),
          new ThreadPoolExecutor.AbortPolicy());
  private final Set<String> local = ConcurrentHashMap.newKeySet();
  private final String owner = UUID.randomUUID().toString();
  private volatile boolean closing;

  public Worker(Runs r, Workflow w, Ingestion i, Environment e) {
    runs = r;
    workflow = w;
    ingestion = i;
    enabled = e.getProperty("copilot.worker-enabled", Boolean.class, true);
  }

  @Scheduled(fixedDelayString = "${copilot.poll-ms:200}")
  public void poll() {
    if (!enabled || closing) return;
    runs.expireWaits();
    ingestion.dispatch();
    for (String id : runs.ready(4)) {
      if (!local.add(id)) continue;
      try {
        pool.submit(
            () -> {
              try {
                workflow.tick(id, owner);
              } finally {
                local.remove(id);
              }
            });
      } catch (RejectedExecutionException ex) {
        local.remove(id);
      }
    }
  }

  @PreDestroy
  public void stop() {
    closing = true;
    pool.shutdown();
    try {
      pool.awaitTermination(35, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
