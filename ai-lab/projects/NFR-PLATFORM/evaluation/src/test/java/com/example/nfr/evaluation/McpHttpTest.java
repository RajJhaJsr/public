package com.example.nfr.evaluation;

import static org.junit.jupiter.api.Assertions.*;

import com.example.nfr.core.*;
import com.example.nfr.policy.PolicyApplication;
import org.junit.jupiter.api.Test;

class McpHttpTest {
  @Test
  void authenticatedSdkClientCallsRealStatelessMcpServer() {
    try (var app =
        new AppHarness(
            PolicyApplication.class,
            "--nfr.worker.enabled=false",
            "--spring.flyway.enabled=false",
            "--spring.ai.mcp.server.enabled=true",
            "--spring.ai.mcp.server.protocol=STATELESS",
            "--spring.ai.mcp.server.type=SYNC")) {
      var client =
          new PolicyMcpClient(app.base, AppHarness.token("acme", "policy-service", "policy.read"));
      try {
        assertTrue(client.lookup("commercial").contains("policy:commercial:v1"));
        assertThrows(Types.Denied.class, () -> client.lookup("payments-admin"));
      } finally {
        client.close();
      }
    }
  }
}
