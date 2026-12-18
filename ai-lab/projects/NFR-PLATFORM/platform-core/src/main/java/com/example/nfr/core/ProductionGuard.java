package com.example.nfr.core;

import jakarta.annotation.PostConstruct;
import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class ProductionGuard {
  private final Environment env;

  public ProductionGuard(Environment env) {
    this.env = env;
  }

  @PostConstruct
  void validate() {
    if (!Arrays.asList(env.getActiveProfiles()).contains("production")) return;
    if (!"oidc".equals(env.getProperty("nfr.auth.mode")))
      throw new IllegalStateException("PRODUCTION_REQUIRES_OIDC");
    if (env.getProperty("nfr.fixtures.enabled", Boolean.class, false))
      throw new IllegalStateException("PRODUCTION_FORBIDS_FIXTURES");
    if (!env.getProperty("spring.datasource.url", "").startsWith("jdbc:postgresql:"))
      throw new IllegalStateException("PRODUCTION_REQUIRES_POSTGRESQL");
    if (!"live".equals(env.getProperty("nfr.model.mode")))
      throw new IllegalStateException("PRODUCTION_REQUIRES_LIVE_MODEL");
    if (!env.getProperty("nfr.temporal.tls", Boolean.class, false))
      throw new IllegalStateException("PRODUCTION_REQUIRES_TEMPORAL_TLS");
  }
}
