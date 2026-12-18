package com.example.nfr.core;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "nfr.policy.transport", havingValue = "mcp")
public class ServiceTokenSupplier implements Supplier<String> {
  private final Environment env;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private String cached;
  private long validUntil;

  public ServiceTokenSupplier(Environment env) {
    this.env = env;
  }

  @Override
  public synchronized String get() {
    String fixed = env.getProperty("nfr.policy.mcp-token", "");
    if (!fixed.isBlank()) return fixed;
    long now = System.nanoTime();
    if (cached != null && now < validUntil) return cached;
    URI uri = URI.create(required("nfr.policy.token-url"));
    if (uri.getUserInfo() != null
        || !(uri.getScheme().equals("https")
            || uri.getScheme().equals("http")
                && Set.of("localhost", "127.0.0.1").contains(uri.getHost())))
      throw new Types.Denied("TOKEN_ENDPOINT_REQUIRES_TLS");
    String body =
        "grant_type=client_credentials&client_id="
            + encode(required("nfr.policy.client-id"))
            + "&client_secret="
            + encode(required("nfr.policy.client-secret"))
            + "&scope="
            + encode(env.getProperty("nfr.policy.scope", "policy.read"));
    try {
      var request =
          HttpRequest.newBuilder(uri)
              .timeout(Duration.ofSeconds(3))
              .header("Content-Type", "application/x-www-form-urlencoded")
              .POST(HttpRequest.BodyPublishers.ofString(body))
              .build();
      var response = http.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != 200 || response.body().length() > 64000)
        throw new IllegalStateException("SERVICE_TOKEN_UNAVAILABLE");
      Map<?, ?> result = Json.read(response.body(), Map.class);
      Object token = result.get("access_token"), expiry = result.get("expires_in");
      if (!(token instanceof String value)
          || value.isBlank()
          || !(expiry instanceof Number seconds)
          || seconds.longValue() < 5)
        throw new IllegalStateException("INVALID_SERVICE_TOKEN_RESPONSE");
      cached = value;
      validUntil =
          now
              + Duration.ofSeconds(
                      Math.max(1, Math.min(seconds.longValue() - 1, seconds.longValue() - 60)))
                  .toNanos();
      return cached;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("TOKEN_REQUEST_INTERRUPTED");
    } catch (java.io.IOException e) {
      throw new IllegalStateException("SERVICE_TOKEN_UNAVAILABLE");
    }
  }

  private String required(String key) {
    String value = env.getProperty(key, "");
    if (value.isBlank())
      throw new IllegalStateException("Missing service identity configuration: " + key);
    return value;
  }

  private String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
