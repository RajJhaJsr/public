package com.learn.claimdesk.p03_tooldesign;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.Pipe;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.springframework.ai.mcp.modern.InMemorySyncToolRepository;
import org.springframework.ai.mcp.modern.McpModernToolUtils;
import org.springframework.ai.mcp.modern.client.McpModernConnectionInfo;
import org.springframework.ai.mcp.modern.client.SyncModernMcpConnection;
import org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.modern.McpSchema.Implementation;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.StdioMcpClientTransport;
import io.modelcontextprotocol.modern.server.HmacRequestStateCodec;
import io.modelcontextprotocol.modern.server.McpServer;
import io.modelcontextprotocol.modern.server.feature.ToolsFeature;
import io.modelcontextprotocol.modern.server.transport.StdioMcpTransport;

/**
 * A real MCP server and a real MCP client in ONE JVM, joined by two in-memory pipes.
 * <p>
 * The stdio transport is how most local MCP servers run: the client starts the server as a
 * process and they exchange one JSON-RPC message per line over stdin/stdout. Here the "stdin"
 * and "stdout" are {@link Pipe}s, so there is no process and no port, but every byte that
 * crosses is the real protocol (MCP 2026-07-28, the SDK's "modern" API). Each line is printed.
 * <pre>
 *   Spring AI ToolCallback --&gt; McpSyncClient --pipe--&gt; StdioMcpTransport --&gt; McpServer --&gt; @Tool method
 *          (model side)          (client)       JSON-RPC     (server)                     (your code)
 * </pre>
 */
public class McpBridge implements AutoCloseable {

    public static final String CONNECTION = "claimdesk-docs";

    private final StdioMcpTransport serverTransport;
    private final StdioMcpClientTransport clientTransport;
    private final McpSyncClient client;

    /** Serves the given Spring AI tools over MCP and connects a client to them. */
    public McpBridge(List<ToolCallback> toolsToExpose) {
        Pipe clientToServer = open();
        Pipe serverToClient = open();

        // ---- server side: Spring AI converts each ToolCallback into an MCP tool (name, description,
        // input schema, handler). A thrown exception becomes a result with isError=true.
        InMemorySyncToolRepository tools = InMemorySyncToolRepository.builder()
                .tools(McpModernToolUtils.toSyncTools(toolsToExpose))
                .build();
        McpServer server = McpServer.builder()
                .serverInfo(Implementation.builder("claimdesk-document-server", "1.0").build())
                .feature(ToolsFeature.ofSync(tools))
                // Seals state for multi-round requests. A fixed demo key keeps the log quiet; a real
                // server loads a secret shared by all its instances.
                .requestStateCodec(HmacRequestStateCodec.builder()
                        .key("claimdesk-learning-demo-key-not-a-secret".getBytes(StandardCharsets.UTF_8)).build())
                .build();
        this.serverTransport = new StdioMcpTransport(server, McpJsonDefaults.getMapper(),
                Channels.newInputStream(clientToServer.source()),
                new LinePrinter("  [mcp server -> client] ", Channels.newOutputStream(serverToClient.sink())));
        this.serverTransport.start().subscribe(); // reads requests on its own thread until closed

        // ---- client side: the same SDK, speaking to the server through the other ends of the pipes.
        this.clientTransport = StdioMcpClientTransport.builder(
                Channels.newInputStream(serverToClient.source()),
                new LinePrinter("  [mcp client -> server] ", Channels.newOutputStream(clientToServer.sink())))
                .start();
        this.client = McpClient.sync(clientTransport)
                .clientInfo(Implementation.builder("claimdesk-agent", "1.0").build())
                .callTimeout(Duration.ofSeconds(10))
                .build();
    }

    /** The raw MCP client: list tools, call a tool, read the CallToolResult (with isError). */
    public McpSyncClient client() {
        return client;
    }

    /**
     * The server's tools as Spring AI ToolCallbacks, so ChatClient or our AgentLoop can use them
     * like local @Tool methods. The model cannot tell where a tool runs: it only sees definitions.
     */
    public List<ToolCallback> toolCallbacks() {
        SyncModernMcpConnection connection = SyncModernMcpConnection.shared(
                new McpModernConnectionInfo(CONNECTION, Implementation.builder("claimdesk-agent", "1.0").build()),
                client);
        return List.of(SyncModernMcpToolCallbackProvider.builder().connection(connection).build().getToolCallbacks());
    }

    @Override
    public void close() {
        clientTransport.close();
        serverTransport.closeGracefully().block(Duration.ofSeconds(5));
    }

    private static Pipe open() {
        try {
            return Pipe.open();
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Passes bytes through and prints each complete line: the JSON-RPC messages on the wire. */
    private static final class LinePrinter extends OutputStream {

        private final String prefix;
        private final OutputStream target;
        private final ByteArrayOutputStream line = new ByteArrayOutputStream();

        LinePrinter(String prefix, OutputStream target) {
            this.prefix = prefix;
            this.target = target;
        }

        @Override
        public synchronized void write(int b) throws IOException {
            target.write(b);
            if (b == '\n') {
                String text = line.toString(StandardCharsets.UTF_8);
                System.out.println(prefix + (text.length() > 300 ? text.substring(0, 297) + "..." : text));
                line.reset();
            }
            else {
                line.write(b);
            }
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            for (int i = offset; i < offset + length; i++) {
                write(bytes[i]);
            }
        }

        @Override
        public void flush() throws IOException {
            target.flush();
        }

        @Override
        public void close() throws IOException {
            target.close();
        }
    }
}
