package com.example.nfr.core;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OperationalMetrics {
  private final JdbcTemplate db;
  private final AtomicLong pending = new AtomicLong(),
      dead = new AtomicLong(),
      active = new AtomicLong(),
      waiting = new AtomicLong();

  public OperationalMetrics(JdbcTemplate db, MeterRegistry registry) {
    this.db = db;
    registry.gauge("nfr.outbox.pending", pending);
    registry.gauge("nfr.outbox.dead", dead);
    registry.gauge("nfr.runs.active", active);
    registry.gauge("nfr.approvals.waiting", waiting);
  }

  @Scheduled(initialDelay = 10000, fixedDelay = 10000)
  public void refresh() {
    pending.set(
        db.queryForObject(
            "select count(*) from outbox where state in ('NEW','LEASED')", Long.class));
    dead.set(db.queryForObject("select count(*) from outbox where state='DEAD'", Long.class));
    active.set(
        db.queryForObject(
            "select count(*) from runs where status in"
                + " ('QUEUED','RUNNING','WAITING_FOR_APPROVAL','EXECUTING')",
            Long.class));
    waiting.set(
        db.queryForObject(
            "select count(*) from runs where status='WAITING_FOR_APPROVAL'", Long.class));
  }
}
