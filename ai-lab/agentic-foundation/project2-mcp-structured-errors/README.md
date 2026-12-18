# Project 2 — MCP Integration & Structured Tool Errors

Standalone continuation of Project 1, certification task 2.2. Java 21 / Spring Boot 4.2.0 / Spring AI 2.1.0. The LLM is scripted; client/server network calls use actual MCP Streamable HTTP. No API keys, external database or Docker needed. Maven must download dependencies on first build.

## Run in IntelliJ or terminal

Open the **root pom.xml** as a Maven project. Set JDK 21. From the extracted root:

```bash
mvn clean package
```

Terminal 1 (leave running):

```bash
java -jar mcp-server/target/mcp-server-1.0.0.jar
```

Terminal 2:

```bash
java -jar mcp-client/target/mcp-client-1.0.0.jar --stage=all
java -jar mcp-client/target/mcp-client-1.0.0.jar --stage=2.7
java -jar mcp-client/target/mcp-client-1.0.0.jar --stage=2.10
```

The client exits after its selected stage(s); the server stays up. `PASS 2.x` means the corresponding runtime checks passed. The all-stage run must print 10 PASS markers. Stop the server with Ctrl+C. If port 8081 is busy, start server with `--server.port=8082` and client with `--spring.ai.mcp.client.streamable-http.connections.bank.url=http://127.0.0.1:8082`.

Alternatively run `ServerApplication` and `ClientApplication` as IntelliJ main classes (program argument `--stage=2.10` for the client). `mvn clean test` runs unit tests, not a live server. The all-stage CLI is the separate two-process integration smoke test. The build is unverified here; see docs/VALIDATION.md.

## Modules

| Module | Responsibility |
|---|---|
| common | ToolResult, PaymentService fixture, bounded retry policy |
| mcp-server | Real Spring AI MCP server, annotated tools, structured wire results |
| mcp-client | Real MCP client, discovery, native and structured callbacks, reused agent loop and model stub, CLI stages |

## Read next

- `docs/TUTORIAL.md` — ten implementation stages, execution traces, exercises and production decisions.
- `docs/VALIDATION.md` — checks actually performed and limitations.
- `docs/ERROR-CONTRACT.md` — wire examples and retry behavior.

**Security boundary:** demo only, loopback interface and fictional read-only records. No actual authentication or Origin validation. Do not deploy publicly or use real payment data. The permission error is a simulated business fixture, not access control. Add authentication, per-user authorization, Origin checks, TLS and network policy in production.
