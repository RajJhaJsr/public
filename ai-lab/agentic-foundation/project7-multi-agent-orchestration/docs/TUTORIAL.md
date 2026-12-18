# Project 7 — Multi-Agent Architecture & Orchestration: 28-stage tutorial

## Goals and prerequisites

Build a hub-and-spoke research system that can delegate a broad investigation, isolate worker context, recover unavailable sources, and preserve exact facts and source provenance. Reuses Project 1's manual Spring AI tool loop, Project 2's structured errors, Project 3's immutable snapshots (in-memory here), Project 5's structured output and Project 6's parallel execution patterns. Run each stage with `mvn spring-boot:run "-Dspring-boot.run.arguments=--stage=7.N --trace"` (replace N). CLI output uses mock financial data only. No live model is contacted.

### Scenario and contracts

The fictional bank has Q3 reported revenue USD 125m, an independent Q3 estimate USD 123m (scope not fully reconciled), prior-quarter revenue USD 110m, cash USD 40m and risk exposure USD 10m. An outage returns a provisional subtotal USD 8m and a structured error; alternate evidence recovers the total. The subtotal is explicitly a different metric. Source URLs use `example.invalid` intentionally. They are not real sources.

| Agent | Tool | Scope |
|---|---|---|
| Coordinator | `delegate_task` | Approved candidate task IDs; no direct financial data retrieval |
| Search | `search_public` | Assigned topic, public release fixtures |
| Analysis | `load_document` | Assigned topic, approved documents only |
| Alternative | `search_alternate` | Assigned topic, approved fallback evidence |
| Synthesis | `verify_fact` (separate example) | Already supplied claim IDs only |

`Result` carries a task, status, claims and optional failure. `Source` carries URL, document, page, excerpt, publication date, collection date and method. `Claim` links values, units, period and characterization to a list of sources. `Context` contains the question, topic and task-relevant facts. The coordinator owns `Snapshot` and all communication. The Spring AI adapter uses a new `ChatModel` per model call/agent loop; no implicit history sharing. `--trace` shows exact model-visible inputs; don't log sensitive production prompts.

## Module 7A — Multi-Agent Fundamentals

### 7.1 Agent abstraction and AgentDefinition equivalent
**Problem:** Ad hoc ChatClient instances have no declared capabilities. `Domain.Definition` and `Registry` define role, description, system prompt and allowed tool names. Run 7.1 to inspect all four definitions. In Spring AI, tool callbacks are attached to the individual request, not globally resolved. Check: synthesis allows `verify_fact` only. Production: version the agent definition and its schema independently. Task 1.3.

### 7.2 Coordinator and worker agents
`Coordinator.run` takes a `Request`; `SpringAgents.initial` drives a coordinator tool loop, and `SpringAgents.run` drives each worker loop. `Ports.Planner` and `Worker` separate orchestration from model adapters. Run a liquidity-only request; one search worker returns a structured result. Check: unnecessary revenue and risk workers are not started. Production: keep an explicit orchestration boundary. Task 1.2.

### 7.3 Hub-and-spoke architecture
All worker results flow back to `Coordinator.dispatch` and are appended to its snapshot. Workers receive no peer references. Run 7.3 to inspect four independent task results. Unlike a peer mesh, no worker initiates another worker's task. Check: coordinator owns all result aggregation and failure mapping. Production: correlation IDs, distributed traces and per-agent quotas. Task 1.2.

### 7.4 Subagent invocation through tools
`SpringAgents.DelegateTool` is the Task-tool equivalent. The stub emits one `AssistantMessage.ToolCall` per candidate in a single response. `ManualAgent` invokes `ToolCallingManager`, validates allowed names and call IDs, appends tool results, then waits for the model's completed response. Callbacks admit IDs only; after admission the coordinator dispatches the tasks concurrently. Run 7.4 with `--trace` to see four tool calls and admission responses (7.11 runs the actual parallel workers). Unknown or duplicate task IDs are rejected. Production: allow model-proposed task arguments but validate them against authenticated scope, quotas and tool schemas; admission should be idempotent. Task 1.3.

### 7.5 Agent-specific system prompts
`Registry` defines role-specific prompts. Analysis is restricted to approved documents and exact evidence; synthesis cannot perform new searches. The adapter supplies role prompt via `SystemMessage`. Run 7.5 to inspect prompts and a document analysis. Test: only assigned evidence should appear. Prompt restrictions guide model behavior but cannot replace tool authorization. Tasks 1.3, 2.3.

### 7.6 Scoped tools and agent capabilities
`Registry.require` checks tool and `FixtureGateway.fetch` enforces topic scope. Each worker registers only its own annotated tool with `ToolCallbacks.from`. `verify_fact` permits a narrow lookup of already supplied facts. `SpringAgents.choice` additionally demonstrates actual `AnthropicChatOptions` AUTO/ANY/FORCED/NONE with scripted provider behavior; validates required tool presence before invoking the manager. Run 7.6 to see a denied wrong tool, narrow verification, valid choice modes and forced-choice violation. Tests: cross-topic call rejected; missing forced tool rejected. Production: use auth at the source, tenant scope and least privilege; tool choice is not authorization. Task 2.3.

### 7.7 Dynamic agent selection
`ScriptedPlanner.initial` selects only required roles/topics, based on explicit host-supplied topics. Revenue needs two sources; cash needs one. The stub selects candidate IDs through the coordinator tool. Run 7.7 to compare narrow and broad requests. This is deterministic candidate planning, not a natural-language understanding evaluation. Production: model may propose a plan from the question, then host validates completeness and scope. Task 1.2.

## Module 7B — Context & Parallel Execution

### 7.8 Isolated subagent context
`Context.forTask` filters prior facts to the assigned topic. Fresh worker `ChatModel` receives a new prompt; no coordinator transcript. Run 7.8: risk worker gets only risk facts, not revenue or cash. Check `--trace`; the overall question is explicitly shared, so it must be sanitized in a multi-tenant deployment. Task 1.2/1.3.

### 7.9 Explicit context passing
`ResearchLab` passes prior revenue observations explicitly to another revenue analysis task. The prompt includes the goal, scope, key facts and task instructions. Run 7.9. Test: the same task without relevant facts has no inherited history. Production: include only needed facts, distinguish facts from instructions and enforce access on each field. Task 1.3.

### 7.10 Structured inter-agent contracts
`Result` distinguishes `SUCCESS`, `EMPTY`, `PARTIAL`, `FAILED` and validates their invariant combinations. Spring's tool response data is JSON-decoded into `Result`; final model prose is not used as evidence. Run 7.10 to inspect claims and nested sources. Test: invalid status/claims pairing is rejected. Production: version and validate schemas at ingress and egress; source signatures and tenant tags may be needed. Tasks 1.3, 5.3, 5.6.

### 7.11 Parallel subagent invocation
Coordinator uses bounded `ExecutorService.invokeAll` with a common batch deadline. Run 7.11 to inspect different worker thread names. The core test uses a latch to prove four workers overlap. Multiple coordinator tool requests are emitted together; actual fan-out happens in the host, not dependent on framework callback order. Production: bounded concurrency per provider, backpressure, cancellation and network-level timeouts. Task 1.3.

### 7.12 Task decomposition and scope partitioning
`ScriptedPlanner` defines unique role/topic lanes. Revenue search reads reported/prior figures, analysis reads independent estimate. Coordinator rejects outside-topic tasks, duplicate IDs and repeated lanes. Run 7.12. Test: four lanes for broad request. Production: define disjoint scopes by source, geography, entity or metric and keep evidence reconciliation separate. Task 1.2.

### 7.13 Session forking
`Snapshot.fork` creates a new immutable branch with parent ID, request and existing results. Run 7.13: intentionally start with budget one, fork, then resume only uncompleted lanes. Parent remains unchanged. This is an in-memory structured baseline, not a cloned Spring AI session or persistent database checkpoint. Production: reuse Project 3's durable versioned state with optimistic locking. Tasks 1.7, 1.3.

### 7.14 Structured upstream outputs and context optimization
`Synthesis.compact` bounds number of relevant claims while preserving metadata for each selected claim; it includes included/total count. Run 7.14 to compare the compact worker context with complete structured synthesis inputs. Tests: no unrelated claims and visible truncation. Production: use actual token counts, prioritize exact amounts and dates, maintain out-of-band evidence store; never truncate final provenance. Task 5.1.

### 7.15 Key findings first and metadata preservation
`Synthesis.report` puts coverage, numeric observations and unresolved comparisons before evidence details. The Spring synthesis request places coverage before serialized results. Run 7.15. Tests: source dates, excerpts and methodology present. Production: section-aware context assembly mitigates lost-in-the-middle issues; do not assume it guarantees perfect recall. Tasks 5.1, 5.6.

## Module 7C — Reliability & Recovery

### 7.16 Subagent local error recovery
`FixtureGateway.fetch` retries a transient risk lookup at most twice total. Scenario RECOVERABLE fails first, then succeeds; run 7.16, expected attempts=2 and SUCCESS. The error never needs escalation. Retry is immediate for demonstration; production needs jittered exponential backoff, deadlines, idempotency and shared retry budgets. Tasks 2.2, 5.3.

### 7.17 Structured error propagation
Run 7.17: search outage produces FAILED with `TRANSIENT`, `retryable`, attempted query, attempts, code and alternate; permission denial is FAILED/nonretryable; valid empty is EMPTY and no error. `Failure` carries actionable details. This project uses local tools with MCP-style contracts, not a live MCP connection (Project 2 covers it). Production: map actual transport and protocol errors consistently and do not leak internal exception details. Tasks 2.2, 5.3.

### 7.18 Partial results
An analysis worker can retain provisional subtotal despite source failure. Run 7.18: PARTIAL with one claim and retry-exhausted failure. The coordinator retains partial evidence after fallback. Tests: partial status requires both evidence and failure; subtotal metric remains separate. Production: mark freshness, completeness and units; avoid promoting partial observations to totals. Task 5.3.

### 7.19 Timeout and execution failure handling
TIMEOUT fixture sleeps longer than the common deadline. Coordinator cancels outstanding futures, returns `BATCH_DEADLINE` failure for unfinished work and keeps successful tasks. Run 7.19. Core tests verify timeout and worker exception isolation. Java interruption is cooperative, not hard process termination; enforce provider HTTP timeouts and consider process isolation for non-cooperative workers. Task 5.3.

### 7.20 Coordinator-driven recovery decisions
Run 7.20: limit first pass to one round, inspect PARTIAL risk, and ask planner to refine. The Spring adapter re-invokes synthesis planning with typed prior results and coverage, then emits a targeted alternative delegate tool call. Nonretryable permission failures do not automatically trigger alternate access. Production: make recovery decisions based on failure categories and source permissions, not a blind retry. Tasks 1.2, 5.3.

### 7.21 Targeted task re-delegation
Run 7.21: OUTAGE triggers one alternate risk task, not a rerun of revenue or liquidity. Report marks risk `RECOVERED_WITH_SOURCE_GAP` and retains the original failure and subtotal. The code limits total tasks and rounds. Test: source failure still visible after recovery. Production: task identity and state must survive restarts; replay safely. Tasks 1.2, 5.3.

### 7.22 Iterative refinement and coverage verification
Run 7.22 to compare budget-one incomplete coverage and fully investigated scope. Coordinator synthesizes after each batch and requests further tasks until no admissible task remains, or task/round budget ends. The planner fills missing lanes, not just missing topics. The report explicitly records `MISSING` and `PARTIAL_SCOPE`; a task budget is not a success signal. Production: coverage checklist from user requirements, explicit stop reasons, cost and time ceilings. Task 1.2.

## Module 7D — Synthesis & Provenance

### 7.23 Structured claim-source mappings
`Claim` stores metric/value/unit/period/characterization and one or more `Source` objects. Run 7.23 to inspect IDs and evidence. No source-free claim is admitted by the record constructor. Production: verify references against immutable source version and exact offsets; never trust a model's invented citations. Task 5.6.

### 7.24 Citation and source metadata preservation
`SpringAgents.synthesisPlan` uses real ChatClient `.entity(..., spec -> spec.validateSchema())` to obtain proposed claim IDs. The host rejects missing or invented IDs. `Synthesis` merges equivalent values while preserving distinct sources and renders an evidence register with excerpts and dates. Run 7.24. Note: this validates identity coverage, not semantic accuracy of a live model. Task 5.6.

### 7.25 Conflicting source information
`Synthesis` groups by topic/metric/unit/period and separates different values into unresolved comparisons. Run 7.25: Q3 revenue 123m and 125m retained with their distinct source characterizations; no winner. Production: resolve scope/method differences before comparing; do not treat disagreement as proof either source is wrong. Task 5.6.

### 7.26 Publication and collection date handling
Run 7.26: Q2 revenue 110m is separate from Q3 figures; source collection date and publication date are both preserved. The period is explicit fixture metadata; production must normalize timezone, fiscal calendars, revisions and point-in-time validity. Task 5.6.

### 7.27 Coverage gaps and uncertainty annotations
Run 7.27: compare DENIED (UNAVAILABLE), EMPTY (VALID_EMPTY), OUTAGE (RECOVERED_WITH_SOURCE_GAP). `COVERED` means planned evidence returned, not verified truth; `PARTIAL_SCOPE` means a planned lane was never attempted. Report failures, not just successful content. Production: map coverage to required sources and reviewer sign-off. Tasks 5.3, 5.6.

### 7.28 Consolidated report generation
Run 7.28 or `--stage=report --scenario=outage --output=report.md`. Coordinator gathers typed results; fresh Spring synthesis plan must retain every claim ID; deterministic renderer outputs financial observations as a table, comparisons as annotated prose, and gaps with attempted queries. See `SAMPLE-REPORT.md` for actual core output. Production: validate all citations, sanitize Markdown output, store immutable evidence, trace all decisions, and add human review for consequential findings. Task 5.6.

## Spring AI internals and alternatives

| Capability | This implementation | Alternatives / production notes |
|---|---|---|
| Model call | Fresh `ChatModel` stub; `ChatClient` for typed synthesis | Provider model with live credentials, evaluations and rate limits |
| Tool loop | `ToolCallingManager` + `ManualAgent` | `ToolCallingAdvisor` for simpler automatic loops; retain budgets and scope checks |
| Task spawning | Annotated `delegate_task` + host dispatch | Custom direct worker callback or agent-framework abstraction; validate untrusted plans |
| Scoped tools | Request-specific callbacks + gateway checks | Dedicated MCP tools per agent, server-side AuthN/AuthZ |
| Context | Explicit typed inputs | Persistent session per worker where needed; strict context budgets |
| Parallelism | Executor with common deadline | Durable task queue / workflow engine for long-running production jobs |
| Recovery | Local retry + targeted alternate dispatch | Jitter, circuit breaker, deadline propagation, idempotency |
| Synthesis | Structured model outline + deterministic renderer | Model-generated prose with evidence validation and reviewer checks |

## Certification mapping

| Task | Stages |
|---|---|
| 1.2 Coordinator-subagent orchestration | 7.2–7.4, 7.7–7.8, 7.12, 7.20–7.22 |
| 1.3 Subagent config, context and spawning | 7.1, 7.4–7.11, 7.13 |
| 2.3 Tool scope and choice | 7.5–7.6 |
| 5.3 Error propagation | 7.16–7.22, 7.27 |
| 5.6 Provenance and uncertainty | 7.10, 7.15, 7.23–7.28 |
| 5.1 Context engineering across agents | 7.8–7.10, 7.14–7.15 |
| 2.2 Local tool recovery and error propagation | 7.16–7.18 |
| 1.7 Forking reused | 7.13 |

## Reference documentation

- Spring AI tool calling: https://docs.spring.io/spring-ai/reference/api/tools.html
- ChatModel manual loop: https://docs.spring.io/spring-ai/reference/2.0/api/tools/chatmodel-tool-calling.html
- Anthropic options: https://docs.spring.io/spring-ai/reference/api/chat/anthropic-chat.html
- Structured output: https://docs.spring.io/spring-ai/reference/2.1-SNAPSHOT/structured-output/native.html

The Spring AI integration APIs are consistent with the earlier projects. Maven compilation and live provider behavior are not verified here. See `VALIDATION.md`.
