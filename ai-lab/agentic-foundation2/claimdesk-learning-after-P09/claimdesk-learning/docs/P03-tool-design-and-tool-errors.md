# P03 - Tool design and tool errors

Use case: the P02 claim agent, made robust. The loop from P02 works; now the **tools** decide
whether the agent picks the right step, recovers from failures and moves money safely.

Run it: `mvn test -Dtest=P03*` (one stage: `mvn test -Dtest=P03ToolDesignTest#stage3*`)

## What you'll learn

- The model picks a tool **only from its name and description**. Vague or overlapping
  descriptions send it to the wrong tool; specific names, an example and a "do not use this
  for X" line fix it. One "always ..." line in the system prompt can override good descriptions.
- **Fewer, focused tools** beat many similar ones, and a narrow tool (`load_claim_document(claimId,
  documentId)`) is safer than a generic one (`fetch_url(anyUrl)`).
- A tool error needs **structure**: `isError`, a category (TRANSIENT, VALIDATION, BUSINESS,
  PERMISSION), `isRetryable`, a message for the model and one safe for the customer. The agent's
  next move depends on the category.
- **"Nothing found" is a success; "couldn't search" is a failure.** A tool that turns an outage
  into an empty list makes the agent tell the customer something false.
- A tool that moves money must be **idempotent**: the same key twice pays once. And **MCP** is the
  open standard for serving tools to any AI app; you will run a real MCP server and client in one JVM.

## The concept in 2 minutes

In P02 the model chose tools well because there were three clear ones. Real agents grow: more
tools, overlapping names, flaky back ends. The model never sees your code, only this:

```
 name:         extract_invoice_totals
 description:  For a REPAIR_INVOICE only: add up the line items and read the stated total.
               Returns currency, lineItemsSum, statedTotal and itemsAddUp.
               Example: {"claimId": "CLM-1001", "documentId": "DOC-5003"}.          <- input + example
               Use it for questions about invoice amounts or totals.                <- when to use
               Do not use it for other document types.                              <- boundary
 input schema: {"claimId": string, "documentId": string}   (generated from the parameters)
```

And after it calls a tool, it sees only the result. So the result must say what happened and
what to do next:

```
  model ──tool call──▶ app runs tool ──▶ ToolResult ──JSON──▶ model decides
                                           │
          ok:      {"isError":false, "data":[...], "nextStep":"To read one, call load_claim_document"}
          error:   {"isError":true, "category":"TRANSIENT", "isRetryable":true,
                    "messageForModel":"Document store unavailable: Timed out ...",
                    "customerMessage":"Our system is not responding right now. ...",
                    "nextStep":"Retry once with the same input. ..."}

  category    retryable  the agent should...
  TRANSIENT   yes        retry the same input once, then give the customer message
  VALIDATION  no         FIX the input (the message says how); never repeat it unchanged
  BUSINESS    no         explain the rule to the customer
  PERMISSION  no         not retry, not work around it; escalate to a person
```

Money adds one more rule. A timeout tells you nothing about whether the payment happened:

```
  approve_payout(key=K) ──▶ bank transfer DONE ──▶ reply lost (timeout) ──▶ TRANSIENT
  approve_payout(key=K) ──▶ key K seen before ──▶ same payout returned, no new money   (idempotent)
  approve_payout(key=K2)──▶ new key = new payment ──▶ PAID TWICE                       (the bug)
```

## How it maps to Spring AI 2.1

| Idea | Spring AI 2.1 / MCP SDK | In this project |
|---|---|---|
| What the model sees of a tool | `ToolDefinition` (name, description, inputSchema) | printed in stage 1 rankings |
| Tool from a method | `@Tool(name, description)` + `@ToolParam`, `ToolCallbacks.from(obj)` | `DocumentTools`, `PayoutTools` |
| Tool from a lambda | `FunctionToolCallback.builder(name, fn).description(..).inputType(..)` | the "bad design" tools in `ToolCatalogs` |
| Tool result to JSON | `DefaultToolCallResultConverter` (Jackson 3) serialises the return value | `ToolResult` record, nulls left out with `@JsonInclude(NON_NULL)` |
| Structured error flag | **none**: Spring AI's `ToolResponse` has no `isError` | our own `ToolResult.isError` + `category` |
| Thrown exception | `DefaultToolExecutionExceptionProcessor` sends the message as a plain result | used in P02; P03 returns errors instead of throwing |
| MCP server | `io.modelcontextprotocol.modern.server.McpServer` + `ToolsFeature.ofSync(repo)` | `McpBridge` |
| Spring AI tools -> MCP tools | `McpModernToolUtils.toSyncTools(callbacks)`, `InMemorySyncToolRepository` | `McpBridge` |
| MCP transport | `StdioMcpTransport` (server) / `StdioMcpClientTransport.builder(in, out)` (client) | joined by two `java.nio.channels.Pipe`s |
| MCP client | `McpClient.sync(transport).build()` -> `McpSyncClient.tools().list()`, `.tool(name).arguments(..).call()` | stage 5a |
| MCP tools -> Spring AI tools | `SyncModernMcpToolCallbackProvider` + `SyncModernMcpConnection.shared(..)` | `McpBridge.toolCallbacks()` |
| MCP `isError` | `CallToolResult.isError()`; Spring AI's callback throws `ToolExecutionException` on it | stage 5a / 5c |

Notes verified against the 2.1.0 jars:
- `spring-ai-mcp` 2.1.0 depends on MCP Java SDK **2.2.0**. Its `modern` packages implement MCP
  protocol revision **2026-07-28**, which has no initialize handshake: every request carries the
  protocol version and client info in `_meta` (you can see it in the stage 5 trace).
- There is no in-memory transport in the SDK, but the stdio transports accept any
  `InputStream`/`OutputStream`. Two `Pipe`s give a real JSON-RPC exchange with no process and no port.
- `SyncModernMcpToolCallbackProvider` prefixes tool names with the connection name
  (`claimdesk_docs_extract_invoice_totals`) so tools from several servers can't collide.

Not used, on purpose: the MCP server/client **starters** (they need a web server or Spring Boot
auto-configuration; the lesson here is the protocol, not the wiring).

## Stage walkthrough

### Stage 1 - descriptions decide which tool is picked

Run: `mvn test -Dtest=P03ToolDesignTest#stage1*`

**1a** sends two questions with two tool sets. Vague: `get_claim_info` "Gets information about a
claim" and `get_claim_data` "Gets data for a claim, including its information". Clear: the P02
tools `get_claim` and `list_claim_documents`.

```
Q: Which documents have you received for claim CLM-1001?
  picked get_claim_info   ranking: [get_claim_info=0[], get_claim_data=0[]]
  picked list_claim_documents   ranking: [list_claim_documents=3[document(name+2), received(desc+1)],
                                          get_claim=-2[document(not-for-2)]]
```

Vague tools score 0 each: a tie, so the first one listed wins, for every question. Clear names win
on their own, and `get_claim`'s line "It does not list documents" actively pushes it away.

**1b** adds `Always summarize the documents first.` to the system prompt. "What is the status of
claim CLM-1001?" now goes to `summarize_document` (6 points from the system line) instead of
`get_claim` (1 point). Good descriptions lose to a pushy instruction.

**1c** routes 20 labelled requests through the 5 tools the agent needs and through 18 tools (the
same 5 plus 13 near-duplicates such as `get_claim_status`, `check_statement`, `list_documents`):

```
What is the status of claim CLM-1001?             | ok   get_claim     | WRONG get_claim_status
accuracy: 5 tools 20/20, 18 tools 17/20
input tokens per call: 5 tools 1228, 18 tools 2157
```

Every miss is a near-duplicate winning on a shared word. And all 18 definitions are sent with
every call, so the bigger catalog also costs ~75% more input tokens on each request.

Breakpoint: `KeywordToolRouter.rank`, watch `points` for each tool.
Change this and predict: delete the `get_claim_status` stub from `ToolCatalogs.eighteen`. Does the
status question now go to `get_claim`? (No: `claim_lookup` also mentions "status" in its
description, ties with `get_claim`, and sorts first. Near-duplicates hide behind each other.)

### Stage 2 - split a generic analyze_document into focused tools

Run: `mvn test -Dtest=P03ToolDesignTest#stage2*`

Before: one tool, `analyze_document(documentId, task)`. Every question maps to it, the intent
hides in a free-text `task`, and the tool can only return the whole text:

```
  model asks: analyze_document {"documentId":"DOC-5003","task":"What is the total on invoice ..."}
  result (110 tokens): "Document DOC-5003 (task: ...):\nFlowFix Plumbing Ltd - INVOICE FF-2291 ..."
```

The model still has to find the lines, add them up and compare. After: three tools with clear
contracts, each returning the answer as named fields that code computed:

```
  model asks: extract_invoice_totals {"claimId":"CLM-1001","documentId":"DOC-5003"}
  result (36 tokens): {"isError":false,"data":{"documentId":"DOC-5003","currency":"GBP",
                       "lineItemsSum":534.60,"statedTotal":534.60,"itemsAddUp":true,"lineItems":4}}
  model asks: verify_statement_against_document {..., "statement":"... the plumber charged 534.60 ..."}
  result (39 tokens): {"isError":false,"data":{"verdict":"SUPPORTED","checked":["534.60"],
                       "evidence":["TOTAL DUE (GBP) ....................... 534.60"]}}
```

Arithmetic and matching are done by Java, which never gets them wrong; the model only chooses.

Breakpoint: `DocumentTools.extractInvoiceTotals`, step through the line loop.
Change this and predict: change `534.60` to `543.60` in the `TOTAL DUE` line of DOC-5003 in
`claim-document-texts.json`. What do `itemsAddUp` and `nextStep` say, and which stage-2 assertion fails?

### Stage 3 - structured errors change the agent's reply

Run: `mvn test -Dtest=P03ToolDesignTest#stage3*`

The same agent (P02's `AgentLoop`, a new system prompt `prompts/v1/tool-design-system.st` that
explains the categories) meets each kind of error:

| Run | What happens | Customer sees |
|---|---|---|
| 3a TRANSIENT | first `find_claim_documents` times out (FaultInjector), the retry works | "Yes. We received the police collision report ..." |
| 3b VALIDATION | `"CLM 1002"` rejected with "Did you mean 'CLM-1002'?"; the model sends the fixed id | same answer |
| 3c BUSINESS | `approve_payout` on CLM-1001 (status WITH_ASSESSOR); no retry, nothing paid | "I can't pay this yet ..." |
| 3d PERMISSION | `load_claim_document(CLM-1001, DOC-5006)`, a document of another claim | "... I've asked a colleague to look into it." |

**3e** shows the most expensive mistake. With the document store down:

```
honest tool  -> customer sees: I can't check your documents right now because our system is not responding. ...
hiding tool  -> customer sees: We have no police report on file for claim CLM-1002. Please send us a copy ...
```

The police report exists (DOC-5006). The tool that hid the outage as `"data":[]` made the agent
state a falsehood with full confidence; the customer now resends a document we already have.

Breakpoint: `DocumentTools.findClaimDocuments`, the `catch` block; and `FaultInjector.check`.
Change this and predict: in 3a, use `failNext("find_claim_documents", Fault.TIMEOUT, Fault.TIMEOUT)`.
How many model calls, and which rule in `P03Script` answers?

### Stage 4 - idempotent payouts, timeouts and constrained tools

Run: `mvn test -Dtest=P03ToolDesignTest#stage4*`

**4a** calls `approve_payout` directly: the same key twice gives one ledger entry (the repeat
returns `alreadyProcessed=true`); a new key for a "retry" makes a second payment.

**4b** is the real-world case. The transfer happens, *then* the reply times out:

```
  [app runs tool] approve_payout(CLM-1006, 9800.00, payout-CLM-1006-1)
  [fault injected] approve_payout -> TIMEOUT        <- money moved, nobody was told
  ...TRANSIENT: "The payment may or may not have been made; retry with the SAME idempotencyKey."
  [app runs tool] approve_payout(CLM-1006, 9800.0, payout-CLM-1006-1)
  ... {"payoutId":"PAY-7001", ..., "alreadyProcessed":true}
ledger: [Payout[payoutId=PAY-7001, ...]]           <- two calls, one payment
```

**4c** compares a constrained tool with a generic one. `load_claim_document` accepts only a
`DOC-nnnn` id of the claim being handled: another claim's document is PERMISSION, a URL is
VALIDATION, and text is capped at 300 characters. `fetch_url` accepts
`http://payments.internal/export?all=true` and "fetches" it: nothing in the tool can say no. In P12
a prompt-injected document will try exactly that.

Breakpoint: `PayoutTools.approvePayout`, the `byKey.get` line and the `faults.check` line.
Change this and predict: move `faults.check("approve_payout")` above `ledger.add(payout)` (the
reply is lost *before* paying). Does the test still pass? Is a key still needed? (Yes: from the
outside, the agent can't tell the two cases apart.)

### Stage 5 - a real MCP server and client in one JVM

Run: `mvn test -Dtest=P03ToolDesignTest#stage5*`

`McpBridge` serves two Spring AI tools (`get_claim`, `extract_invoice_totals`) from an MCP server
and connects an MCP client to it through two in-memory pipes. Every JSON-RPC line is printed:

```
  [mcp client -> server] {"jsonrpc":"2.0","method":"tools/call","id":3,"params":{"name":"get_claim",
                          "arguments":{"claimId":"CLM-9999"},"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",...
  [app runs tool] get_claim(CLM-9999)
  [mcp server -> client] {"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"No claim with id
                          'CLM-9999'. ..."}],"isError":true,...}}
```

- **5a** the raw client: `tools/list` returns both tools with their schemas; a thrown exception
  comes back as a normal result with `isError: true` (not a JSON-RPC protocol error), the same idea
  as our `ToolResult.isError`.
- **5b** `bridge.toolCallbacks()` turns the server's tools into Spring AI `ToolCallback`s named
  `claimdesk_docs_...`. The P02 `AgentLoop` uses them unchanged: the model picks
  `claimdesk_docs_extract_invoice_totals` from its description, the call crosses MCP, the answer
  comes back. The model cannot tell where a tool runs.
- **5c** on the Spring AI side an MCP `isError` result becomes a `ToolExecutionException`, which
  `ToolCallingManager` turns into a tool-result message for the model (as in P02 stage 3b).

Note: our `ToolResult` errors travel inside a *successful* MCP result (`isError: false`, with
`"isError":true` in the JSON text). To map them onto MCP's own flag you would write the server
handler yourself (`McpSyncTool.of(definition, handler)`) instead of `McpModernToolUtils`.

Breakpoint: `McpBridge` constructor; then `SyncModernMcpToolCallback.call` in the Spring AI jar.
Change this and predict: change `CONNECTION` to `"kestrel"`. What tool names does the agent see,
and why does the stage-5b `toolCalls(...)` assertion fail?

## Common mistakes and how the code avoids them

| Mistake | What goes wrong | In this code |
|---|---|---|
| Names like `get_claim_info` / `get_claim_data` | the model guesses; ties go to whichever is listed first | names say the job: `extract_invoice_totals` |
| Descriptions without boundaries | two tools both "fit" | "Do not use it for other document types" lines |
| "Always do X first" in the system prompt | overrides the descriptions for every question | stage 1b shows it; keep tool choice in descriptions |
| Giving the agent every tool | lower accuracy, more tokens per call | `focusedFive`; stage 1c measures both |
| One generic tool with a free-text `task` | the model does parsing and arithmetic it can get wrong | focused tools return computed fields |
| `throw new RuntimeException("operation failed")` | the model can't tell retry from give-up | `ToolResult` with category, retryable, two messages |
| Returning `[]` when the search failed | confident false answers | `findClaimDocuments` returns TRANSIENT; 3e shows the lie |
| Repeating an invalid input | the same error forever | VALIDATION message says how to fix it ("Did you mean ...") |
| A new idempotency key per attempt | double payment | the key is part of the intended payment, reused on retry |
| `fetch_url(anyUrl)`-style tools | reach anything, including internal systems | `load_claim_document` accepts only this claim's document ids |
| Dumping whole records into results | tokens on every later call; key facts buried | short records, `NON_NULL`, 300-char text cap, `nextStep` hints |

## Real model vs this mock (SIMULATION notes)

- **SIMULATION: choosing a tool from descriptions** (`KeywordToolRouter`). A real model matches
  meaning, synonyms and context; the router matches visible keywords with fixed weights so you can
  see *why* a tool wins. The failure modes are the same kind (vague names tie, near-duplicates
  steal requests, a system-prompt "always" dominates); a real model's accuracy numbers would differ.
- **SIMULATION: reacting to error categories** (`P03Script.agentRules`). A real model reads
  `category`, `isRetryable` and `nextStep` and decides; the mock has one rule per category matching
  the same JSON fields. It shows the contract the fields create, not how reliably a model follows
  it. That reliability is why P4 enforces money rules in code.
- **SIMULATION: retrying once** (`andToolCalledFewerThan`). Real models usually retry once when
  told to, but not always; a production agent also caps retries in code.
- Arguments: the router copies ids out of the request with a regex and passes the whole request as
  `statement`. A real model writes cleaner arguments (e.g. only "the plumber charged 534.60").

Everything else is real: the tools, the JSON they return, the fault injection, the idempotency
ledger, and the MCP server, client, transport and JSON-RPC messages.

## What production would add

- Tool descriptions and catalogs under version control with an **evaluation set** (P9): routing
  accuracy is measured on every description change, like stage 1c but with a real model.
- Dynamic tool selection: give each agent or step only the tools it needs (P10), or search a large
  catalog for the relevant few.
- A shared error library mapping every back-end exception (HTTP codes, SQL errors) to a category,
  plus **retry with backoff and jitter in code** for TRANSIENT errors, not only in the model (P13).
- Idempotency keys stored durably (database, with a unique constraint and expiry), not in a map.
- Authorisation in every tool against the signed-in user (P12), audit logs of every payout (P4).
- For MCP: a real transport (stdio process or Streamable HTTP), authentication (OAuth), tool
  allow-lists per client, mapping `ToolResult` errors onto MCP `isError`, and pinning the server
  version so a changed description can't silently change agent behaviour.

## Self-check questions

1. **What does the model know about a tool?** Only its name, description and input schema (and
   later its results). Never its code.
2. **Why did the vague pair send the documents question to `get_claim_info`?** Both scored the
   same (a tie), so the one listed first won. Nothing in either description separated them.
3. **Is "no police report found" an error?** No. It is a successful search with an empty result
   (`isError:false`, `data:[]`). An error is when the search could not be done.
4. **Why does `approve_payout` record the payment before `faults.check`?** To simulate the worst
   case: money moved but the reply was lost. Only the idempotency key makes the retry safe.
5. **What should the agent do with a VALIDATION error vs a TRANSIENT one?** VALIDATION: change the
   input as the message says (repeating it fails again). TRANSIENT: retry the same input, once.

## Interview questions

1. **"Our agent keeps calling the wrong tool. How do you debug it?"** Look at the tool
   definitions exactly as sent: names that say the job, descriptions with input example, output
   and "use X instead when ..." boundaries. Check the system prompt for instructions that push one
   tool. Remove or merge overlapping tools and give the agent only what it needs. Then measure
   routing accuracy on a labelled set of requests before and after each change.
2. **"How should a tool report failures to an LLM agent?"** As a structured result, not an
   exception message: an error flag, a category (transient / validation / business / permission),
   whether retrying can help, a message for the model with the detail it needs, and a separate
   customer-safe message. Never disguise a failure as an empty result. MCP has the same idea in
   `isError` on tool results.
3. **"How do you make an agent that can pay money safe against retries?"** Make the payment tool
   idempotent: the caller sends a key created once per intended payment; the server stores the
   key with the result and answers repeats from that record. Retries after timeouts then can't
   double-pay. Add code-enforced limits and approvals on top (prompt rules aren't enough).
