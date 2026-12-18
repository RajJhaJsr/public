package com.learn.docling;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A stand-in for Docling Serve on a random local port: real HTTP, canned JSON. The official Docling client
 * talks through the JDK HttpClient, so Spring's MockRestServiceServer (which fakes RestClient) can't
 * intercept it: we fake the server instead. Uses the JDK's built-in HttpServer, no extra dependency.
 */
class FakeDoclingServer implements AutoCloseable {

    private final HttpServer server;
    private volatile String convertResponse = "{}";
    private volatile String lastPath;
    private volatile String lastContentType;
    private volatile String lastBody;

    FakeDoclingServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", exchange -> reply(exchange, "{\"status\":\"ok\"}"));
        server.createContext("/v1/convert/", exchange -> {
            lastPath = exchange.getRequestURI().getPath();
            lastContentType = exchange.getRequestHeaders().getFirst("Content-Type");
            lastBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            reply(exchange, convertResponse);
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** The JSON the next conversion returns. */
    void convertWillReturn(String json) {
        this.convertResponse = json;
    }

    String lastPath() {
        return lastPath;
    }

    String lastContentType() {
        return lastContentType;
    }

    String lastBody() {
        return lastBody;
    }

    private static void reply(HttpExchange exchange, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
