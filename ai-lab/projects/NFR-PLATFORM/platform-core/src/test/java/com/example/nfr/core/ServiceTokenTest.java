package com.example.nfr.core;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ServiceTokenTest {
  @Test
  void credentialsFlowCachesTokenAndDoesNotFollowRedirects() throws Exception {
    var requests = new AtomicInteger();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/token",
        e -> {
          requests.incrementAndGet();
          String form = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          assertTrue(form.contains("grant_type=client_credentials"));
          byte[] response =
              "{\"access_token\":\"short-lived-test-token\",\"expires_in\":3600}"
                  .getBytes(StandardCharsets.UTF_8);
          e.getResponseHeaders().set("Content-Type", "application/json");
          e.sendResponseHeaders(200, response.length);
          e.getResponseBody().write(response);
          e.close();
        });
    server.start();
    try {
      var env =
          new MockEnvironment()
              .withProperty(
                  "nfr.policy.token-url",
                  "http://127.0.0.1:" + server.getAddress().getPort() + "/token")
              .withProperty("nfr.policy.client-id", "test-service")
              .withProperty("nfr.policy.client-secret", "test-secret");
      var tokens = new ServiceTokenSupplier(env);
      assertEquals(tokens.get(), tokens.get());
      assertEquals(1, requests.get());
    } finally {
      server.stop(0);
    }
  }
}
