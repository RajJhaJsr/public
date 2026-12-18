package com.example.batch.core;

import static com.example.batch.core.Domain.*;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

/**
 * Optional real Messages Batches REST adapter. Never invoked by the offline labs.
 */
public final class AnthropicBatchModelClient implements BatchModelClient {
    private static final String BASE = "https://api.anthropic.com/v1/messages/batches";
    private final String key, model;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).followRedirects(HttpClient.Redirect.NEVER).build();

    public AnthropicBatchModelClient(String key, String model) {
        if (key == null || key.isBlank() || model == null || model.isBlank())
            throw new IllegalArgumentException("Set ANTHROPIC_API_KEY and ANTHROPIC_MODEL");
        this.key = key;
        this.model = model;
    }

    private String path(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}")) throw new IllegalArgumentException("Invalid batch ID");
        return "/" + id;
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(BASE + path)).timeout(Duration.ofSeconds(60)).header("Authorization", "Bearer " + key).header("anthropic-version", "2026-10-21");
    }

    private void check(int status) throws IOException {
        if (status < 200 || status >= 300)
            throw new IOException("Anthropic HTTP " + status + "; do not blindly retry a POST with an unknown outcome");
    }

    private JsonNode exchange(HttpRequest req) throws Exception {
        var r = http.send(req, HttpResponse.BodyHandlers.ofString());
        check(r.statusCode());
        return json.readTree(r.body());
    }

    @Override
    public Status submit(List<Request> requests) throws Exception {
        var rows = validateRequests(requests).stream().map(r -> Map.of("custom_id", r.customId(), "params", Map.of("model", model, "max_tokens", r.maxTokens(), "system", r.prompt(), "messages", List.of(Map.of("role", "user", "content", r.document()))))).toList();
        var body = json.writeValueAsString(Map.of("requests", rows));
        if (body.getBytes(StandardCharsets.UTF_8).length > 32_000_000)
            throw new IllegalArgumentException("Split batch: payload exceeds 32 MB learning cap");
        return parseStatus(exchange(request("").header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()));
    }

    @Override
    public Status getStatus(String id) throws Exception {
        return parseStatus(exchange(request(path(id)).GET().build()));
    }

    @Override
    public Status cancel(String id) throws Exception {
        return parseStatus(exchange(request(path(id) + "/cancel").POST(HttpRequest.BodyPublishers.noBody()).build()));
    }

    Status parseStatus(JsonNode n) {
        var c = n.path("request_counts");
        return new Status(required(n, "id"), Phase.valueOf(required(n, "processing_status").toUpperCase(Locale.ROOT)), new Counts(count(c, "processing"), count(c, "succeeded"), count(c, "errored"), count(c, "canceled"), count(c, "expired")));
    }

    private int count(JsonNode n, String field) {
        var v = n.path(field);
        if (!v.isIntegralNumber() || !v.canConvertToInt())
            throw new IllegalArgumentException("Invalid count: " + field);
        return v.asInt();
    }

    private String required(JsonNode n, String field) {
        var v = n.path(field);
        if (!v.isTextual() || v.asText().isBlank()) throw new IllegalArgumentException("Missing field: " + field);
        return v.asText();
    }

    @Override
    public List<Result> getResults(String id) throws Exception {
        if (getStatus(id).phase() != Phase.ENDED) throw new IllegalStateException("Batch not ended");
        var response = http.send(request(path(id) + "/results").GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var body = response.body()) {
            check(response.statusCode());
            try (var reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                var rows = new ArrayList<Result>();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) rows.add(parseResult(json.readTree(line)));
                }
                return List.copyOf(rows);
            }
        }
    }

    Result parseResult(JsonNode n) {
        String id = required(n, "custom_id");
        var r = n.path("result");
        Outcome o = Outcome.valueOf(required(r, "type").toUpperCase(Locale.ROOT));
        if (o == Outcome.SUCCEEDED) {
            var m = r.path("message");
            var text = new StringBuilder();
            for (var part : m.path("content")) {
                if ("text".equals(part.path("type").asText())) text.append(part.path("text").asText());
            }
            var u = m.path("usage");
            return new Result(id, o, text.toString(), null, null, new Usage(count(u, "input_tokens"), count(u, "output_tokens")));
        }
        if (o == Outcome.ERRORED) {
            var e = r.path("error");
            if (e.has("error")) e = e.path("error");
            String type = e.path("type").asText();
            String msg = e.path("message").asText();
            return new Result(id, o, null, classify(type, msg), msg, null);
        }
        return new Result(id, o, null, null, o.name(), null);
    }

    static ErrorKind classify(String type, String message) {
        String m = message.toLowerCase(Locale.ROOT);
        if (Set.of("overloaded_error", "api_error", "rate_limit_error").contains(type)) return ErrorKind.TRANSIENT;
        if ("invalid_request_error".equals(type)) {
            if (m.contains("context length") || m.contains("prompt is too long") || m.contains("context window"))
                return ErrorKind.CONTEXT_LIMIT;
            return ErrorKind.INVALID_REQUEST;
        }
        return ErrorKind.UNKNOWN;
    }
}
