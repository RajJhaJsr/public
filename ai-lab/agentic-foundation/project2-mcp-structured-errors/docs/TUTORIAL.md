# Project 2 — MCP Integration & Structured Tool Errors

## Objective and architecture

Project 1 called local Java functions. Project 2 calls remote tools without changing the model/tool loop abstraction. MCP is a protocol for discovering and invoking tools; it does not itself reason, select tools or implement the LLM loop. We use legacy/sessionful Streamable HTTP explicitly (`STREAMABLE` server / `LEGACY` client); Spring AI 2.1 also supports the newer modern MCP protocol, but that is outside this project.

| Component | Mechanism |
|---|---|
| StubChatModel | Scripted tool-use and final-answer messages; no actual model inference |
| ManualAgent | Project 1 loop, ToolCallingManager, conversation history and budgets |
| SyncMcpToolCallbackProvider | Native discovery and Spring AI tool definitions |
| StructuredMcpCallback | Reuses discovered definition; returns normalized raw MCP error envelope |
| McpGateway | Invokes McpSyncClient.callTool; separates access/protocol errors from results |
| PaymentMcpTools | @McpTool annotation; CallToolResult with text and structuredContent |
| PaymentService | Deterministic fake payments and failure scenarios |
| RetryPolicy | Bounded local recovery with exponential delay and interrupt preservation |

Execution: Prompt -> StubChatModel -> AssistantMessage.ToolCall -> ToolCallingManager -> ToolCallback -> MCP client -> HTTP /mcp -> MCP server -> PaymentService. Response flows back to ToolResponseMessage and then to the next model call. The native callback is demonstrated before replacing its result handling with the structured adapter. The adapter is not a replacement MCP implementation.

## 2.1 — Build a simple MCP server

Study `ServerApplication`, `PaymentMcpTools`, and server `application.properties`. The WebMVC starter auto-configures a synchronous MCP server, scans the annotated component, generates a schema from annotated parameters, and exposes `/mcp`. Start the server before the client. Run `--stage=2.1` to invoke it over HTTP and assert success. The server doesn't need a model or ChatClient. Unlike a REST controller, MCP exposes a standardized `tools/call` protocol. In production restrict tool registration and avoid public unauthenticated servers.

## 2.2 — Configure Spring AI MCP client

Study client properties and `McpLab` constructor. The client starter configures `McpSyncClient` and initializes it. The session handshake negotiates protocol capabilities; the CLI calls `listTools()` to verify connectivity. Run stage 2.2. Wrong port or server not started causes initialization failure; the error should not be interpreted as no tools. `request-timeout=3s` bounds individual MCP requests; it is not an end-to-end workflow deadline. STDIO is useful for child processes; HTTP for independently deployed services. No SSE-specific transport needed.

## 2.3 — Discovery and registration

Run stage 2.3. `SyncMcpToolCallbackProvider.getToolCallbacks()` converts discovered tools into model-facing callbacks. Inspect the name, description and input schema. A provider may adapt/prefix names to avoid collisions, so the script reads the actual definition instead of hardcoding the model-visible name. The raw gateway uses the original server tool name. Tool discovery is not authorization: allowlist tools, enforce permissions on server and scope callbacks per agent. This lab expects exactly one configured server and one tool.

## 2.4 — Execute MCP tools through the agentic loop

Run stage 2.4. `AgentDemo.run` registers the native discovered callback in `ToolCallingChatOptions`. The stub returns an AssistantMessage.ToolCall with JSON arguments; `ManualAgent` executes it via `ToolCallingManager`, preserving the matching tool call ID and tool response. The next model turn inspects the result. The native callback demo echoes the returned result, not a model-generated interpretation. Trace shows two model calls and one logical tool call. Study `ManualAgent` and `StubChatModel` copied into this standalone project from Project 1. The stub does not demonstrate actual LLM reasoning accuracy.

## 2.5 — Structured responses

Run stage 2.5. Inspect the actual raw result: `structuredContent` is machine-consumable, `content` is the compatible textual fallback. `ToolResult.decode` checks envelope, data rows and error fields. The server uses the SDK CallToolResult builder to set the flag, payload and text explicitly. In production define a versioned output schema and validate semantic constraints such as currency and decimal precision. The demo uses strings for fictional amounts, not a financial ledger. An output schema is not published here because the returned CallToolResult is an envelope; the client validates our application contract explicitly.

## 2.6 — Classify failures

Run stage 2.6. See all four domain categories in `PaymentService`: transient (downstream timeout), validation (malformed ID), business (policy restricted), permission (not authorized). A temporary service failure may recover; a policy violation cannot be fixed by repeating the request. Permission is simulated; never let the model assert real permissions. A generic failure string does not provide enough evidence for recovery decisions.

## 2.7 — MCP isError and metadata

Run stage 2.7. Compare raw wire `isError=true` with the normalized JSON placed into conversation history. `StructuredMcpCallback` preserves the native discovered name and input schema but uses `McpGateway` to read the raw protocol result. It does not assume how the native adapter serializes errors. The stub uses the customer-friendly message; it never treats error data as success. Error metadata is application-defined. A JSON-RPC protocol error, HTTP failure, and tool-level result error are different layers; unknown SDK errors become ACCESS failures. Malformed structured payload becomes PROTOCOL. See ERROR-CONTRACT.md.

## 2.8 — Retryable vs non-retryable failures

Run stage 2.8. `RetryPolicy.execute` tries at most three times, including first attempt. `PAY-FLAKY` succeeds on second request with the same requestId. Validation, business and permission errors stop after one attempt. Code does not depend on parsing error strings. In production use bounded exponential backoff with jitter, explicit transport error classification, circuit breakers and a shared deadline. Never blindly retry non-idempotent writes.

## 2.9 — Empty results versus failures

Run stage 2.9. `PAY-EMPTY` returns success with no records. `PAY-DOWN` returns an error. `ToolResult.empty()` checks both flags, not just `data.isEmpty()`. The agent tells the user no matching payment was found only for a genuine empty success. If the service can't be accessed, say the lookup failed. Avoid swallowing errors and returning an empty list. Exercise: turn off the server after a successful handshake and inspect how a direct gateway call fails; startup failure and mid-call failure have different paths.

## 2.10 — Bounded retries and local tool recovery

Run stage 2.10. It compares exhaustion (PAY-DOWN: 3 attempts) with recovery (PAY-FLAKY: 2). Then both flow through the structured agent loop. Example trace (illustrative):

| Step | PAY-FLAKY | PAY-DOWN |
|---|---|---|
| Model turn 1 | Request get_payment_status | Request get_payment_status |
| Physical MCP request 1 | TRANSIENT | TRANSIENT |
| Physical MCP request 2 | Success | TRANSIENT |
| Physical MCP request 3 | Not needed | TRANSIENT |
| ToolResponseMessage | isError=false, attempts=2 | isError=true, attempts=3, retryExhausted=true |
| Model turn 2 | SETTLED, INR 7300.00 | Service temporarily unavailable |

One logical model tool call can result in multiple physical remote requests; monitor both. The local retry policy owns attempts, so the stub does not retry again. `ManualAgent` budgets model and logical tool calls and checks elapsed time between calls; these do not interrupt a blocked call. For production propagate a shared deadline to each attempt, cap nested retries, enforce cancellation and record per-attempt metrics. The fixture keeps a bounded request-ID set; use a real idempotency store for side effects. Multi-agent recovery and partial-result propagation are deferred to Project 7.

## Tests and further exercises

Run `mvn clean test` for contract, retry, server result and client adapter tests. Use the all-stage CLI with running server for real transport verification. Try invalid requestId, malformed structuredContent, an empty response, and permanent transient failure. CoreSelfTest can run with only Java 21 (see VALIDATION.md).

## Certification mapping — 2.2

| Knowledge / skill | Stage |
|---|---|
| MCP isError | 2.7 |
| Transient/validation/business/permission categories | 2.6 |
| Error category, retry flag, description | 2.5–2.8 |
| Customer-friendly business failures | 2.6–2.7 |
| Valid empty vs access failure | 2.9 |
| Local transient recovery / bounded attempts | 2.8, 2.10 |
| Unresolved failure and partial results to coordinator | Deferred to Project 7 |

## References

- https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/
- https://docs.spring.io/spring-ai/reference/api/mcp/mcp-server-boot-starter-docs.html
- https://docs.spring.io/spring-ai/reference/api/mcp/mcp-client-boot-starter-docs.html
- https://docs.spring.io/spring-ai/reference/api/mcp/mcp-annotations-server.html
- https://java.sdk.modelcontextprotocol.io/v2.2.0/server/
- https://docs.spring.io/spring-ai/reference/api/tools.html
