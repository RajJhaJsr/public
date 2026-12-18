# Architecture decisions and the agent lifecycle

## What the reusable runtime actually is

An agent runtime is the code that owns an agent run between requests: it knows which step is active, what may execute next, what has already happened, how much budget remains, and how the run stops or resumes. “Explicit lifecycle” means these decisions have named states and enforceable transitions. It does not mean a particular vendor SDK is required.

Here, Spring AI supplies model and tool abstractions. Temporal supplies durable execution, recorded Activity outcomes, timers, signals and child workflows. Our `platform-core` module supplies the business lifecycle, authorization, budgeting, evidence rules, audit and admission policy. **Spring AI + Temporal can implement a reusable agent runtime; those libraries do not automatically provide the application policies.**

| State | Entry condition | Allowed next action | Durable evidence |
|---|---|---|---|
| QUEUED | Authorized request committed | Deliver start command | Request, budget, audit, outbox |
| RUNNING | Worker prepares run | One model turn, authorized read tools, next turn | Temporal history, model results and audit |
| WAITING_FOR_APPROVAL | Code validates a proposed refund | Independent review, cancel or expiry | Exact proposal/hash, durable timer |
| EXECUTING | Recorded ACCEPT for current proposal | Revalidate resource and execute idempotently | Reviewer decision and operation key |
| COMPLETED | Valid result or confirmed business effect | Feedback; no repeat mutation | Final result, audit, outcome feedback |
| FAILED / INCOMPLETE | Exhausted infrastructure recovery or missing work | Inspect; submit a corrected new run | Failure reason / missing unit identities |
| NEEDS_REVISION / OVERRIDDEN | Escalation, failed quality gate or reviewer decision | Human resolution or a new request | Decision and defects |
| EXPIRED / CANCELLED / BUDGET_EXHAUSTED | A stopping rule fires | Reconcile any in-flight side effects | Terminal state and reservations |

The workflow is the execution authority. SQL is the API projection and holds admission, budget, approval and action records. They cannot share one distributed transaction: the outbox and reconciler bridge this boundary. A projection may briefly lag execution. Completed business actions must always be reconciled against the authoritative downstream system.

## ADR 1 — Durable orchestration owns the loop

**Decision:** one model invocation per Activity, one tool invocation per Activity; the deterministic workflow chooses subsequent steps. Never call JDBC, HTTP, Spring AI, clocks or arbitrary executors directly from workflow code.

**Reason:** worker failure should replay recorded results rather than reissue completed model calls or actions. A human decision may arrive after the originating HTTP request is gone. Temporal records the progress needed to resume.

**Tradeoff:** recorded inputs and outputs increase history size and privacy exposure. Keep documents bounded, isolate evidence, define retention and introduce encrypted external references for larger or more sensitive deployments. Durability does not make a remote action exactly once.

## ADR 2 — Application-owned lifecycle hooks

`LifecycleHooks` wraps model/tool execution with policy-adjacent audit events and observations. These are normal Java extension points we own, not a claim that Spring AI provides a full agent event bus. A future hook can perform DLP or risk classification, but required checks must fail closed and must not depend on a best-effort telemetry exporter. Audit writes are required; OTLP export is optional.

## ADR 3 — Two application boundaries, one shared runtime

Payments and contract review are separate deployables with separate databases and task queues. They share tested infrastructure classes. Payment policy cannot accidentally become a contract worker's mutation capability: child identities have only review scope, and allowed tool names depend on the domain. The policy MCP service is read-only. The evaluation module tests all of them without creating another production service.

## ADR 4 — Smallest useful execution pattern

The API's trusted request type routes STATUS to SQL, POLICY to one retrieved-context answer, and INVESTIGATE to the bounded loop. The application does not use an LLM to route a known request type. Contract review uses deterministic specialist routing and bounded parallel children. A model-based router is an optional future component requiring its own ambiguity, abstention and evaluation policy.

## ADR 5 — Structured evidence before fluent output

Tool results have evidence IDs. Reports must cite existing IDs. Contract reconciliation checks every assigned ID and version before synthesis. Fluent text, a high model-judge score, or the expected number of messages cannot substitute for missing work. Citation presence still does not prove that the cited source supports the claim; semantic and human evaluation remain required.

## ADR 6 — Local simulator at the financial boundary

`PaymentLedger` atomically applies the refund, operation key and audit in one SQL transaction. A real payment API cannot join that transaction. Its adapter must provide an idempotency key and a queryable operation status; persist intent, reconcile ambiguous timeouts, and prohibit a new refund merely because a caller did not receive an acknowledgement. Production profile configuration does not replace this simulator automatically.

## Comparing the stack choices

| Capability | Spring AI alone | This Spring AI + Temporal runtime | An agent SDK/runtime |
|---|---|---|---|
| Provider/model abstraction | Yes | Spring AI | SDK dependent |
| Native tool definitions | Yes | Spring AI | SDK dependent |
| Choosing and enforcing the loop | Application or advisor configuration | Explicit workflow | Often built in |
| Crash recovery and long human waits | Add infrastructure | Temporal | Verify the actual durability contract |
| Tenant access, financial authorization, retention | Application responsibility | Implemented baseline plus deployment controls | Still application responsibility |
| Budgets, audit semantics, completeness gates | Application responsibility | Explicit shared components | Verify and extend built-ins |

Claude Agent SDK is not required for these business applications. A basic model client, including a Java client, is a transport/API abstraction; whether a particular version offers helper loops does not remove the need for business authorization, durable state and operational policy. This project deliberately keeps those contracts visible and provider-independent.
