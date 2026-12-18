package com.example.evaluation.tools;

import tools.jackson.databind.JsonNode;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import static com.example.evaluation.JsonSupport.JSON;

/** Shared Java HTTP/files/process helpers. Errors never print request bodies or credentials. */
public final class ToolSupport {
    private ToolSupport() {}
    public static final Path ROOT = Path.of("").toAbsolutePath().normalize();
    public static final Path APP_JAR = ROOT.resolve("target/spring-evaluation-lab-1.0.0.jar");
    public static final Path TOOLS_JAR = ROOT.resolve("target/spring-evaluation-lab-1.0.0-tools.jar");
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10)).build();
    public static String env(String key, String fallback) { return System.getenv().getOrDefault(key, fallback); }
    public static String text(JsonNode n, String key) {
        var v = n == null ? null : n.get(key); return v != null && v.isString() ? v.asString() : "";
    }
    public static List<JsonNode> list(JsonNode n) {
        var result = new ArrayList<JsonNode>(); if (n != null && n.isArray()) n.forEach(result::add); return result;
    }
    public static JsonNode read(Path file) throws Exception { return JSON.readTree(Files.readString(file)); }
    public static void save(Path file, Object value) throws Exception {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n");
    }
    public static JsonNode api(String path) throws Exception { return api(path, null); }
    public static JsonNode api(String path, Object body) throws Exception {
        return request(env("LAB_BASE_URL", "http://127.0.0.1:8080") + "/api/ops" + path, body == null ? "GET" : "POST", body, Map.of(), 600);
    }
    public static JsonNode request(String url, String method, Object body, Map<String,String> headers, int timeout) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(timeout))
                .header("Content-Type", "application/json");
        headers.forEach(builder::header);
        var response = HTTP.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300)
            throw new IllegalStateException(method + " " + URI.create(url).getPath() + ": HTTP " + response.statusCode());
        return response.body().isBlank() ? JSON.nullNode() : JSON.readTree(response.body());
    }
    @FunctionalInterface public interface CheckedSupplier<T> { T get() throws Exception; }
    public static <T> T poll(String label, CheckedSupplier<T> work, int timeoutSeconds, int intervalMillis) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        Exception last = null;
        do {
            try { T value = work.get(); if (value != null) return value; }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw e; }
            catch (Exception e) { last = e; }
            Thread.sleep(intervalMillis);
        } while (System.nanoTime() < deadline);
        throw new IllegalStateException(label + " did not become ready" + (last == null ? "" : " (" + last.getClass().getSimpleName() + ")"));
    }
    public static String query(Map<String,?> values) {
        return values.entrySet().stream().map(e -> URLEncoder.encode(e.getKey(), java.nio.charset.StandardCharsets.UTF_8)
                + "=" + URLEncoder.encode(String.valueOf(e.getValue()), java.nio.charset.StandardCharsets.UTF_8))
                .collect(java.util.stream.Collectors.joining("&"));
    }
    public static String javaExecutable() {
        return Path.of(System.getProperty("java.home"), "bin", windows() ? "java.exe" : "java").toString();
    }
    public static boolean windows() { return System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win"); }
    public static int run(List<String> args, Map<String,String> env) throws Exception {
        // Forward through Java's System.out so JUnit can capture subprocess logs safely.
        var builder = new ProcessBuilder(args).directory(ROOT.toFile()).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.INHERIT);
        builder.environment().putAll(env);
        var child=builder.start();
        try (var output=child.getInputStream()) { output.transferTo(System.out); }
        return child.waitFor();
    }
    public static void require(boolean ok, String message) { if (!ok) throw new IllegalStateException(message); }
    public static void success(int code, String label) { require(code == 0, label + " exited " + code); }
    public static List<String> cliCommand(String... args) {
        var command = new ArrayList<>(List.of(javaExecutable(), "-Xms16m", "-Xmx128m", "-XX:+UseSerialGC", "-jar", TOOLS_JAR.toString()));
        command.addAll(List.of(args)); return command;
    }
}
