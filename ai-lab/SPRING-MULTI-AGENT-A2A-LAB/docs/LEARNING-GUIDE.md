# Learn multi-agent orchestration with one order

## Lesson 1 — what are we building?

A customer asks: **“Why is my order late, and can someone review whether a refund is appropriate?”**

A useful answer needs two kinds of expertise. The delivery specialist understands shipment events. The refund specialist understands refund policy. The coordinator owns the overall investigation and checks whether the two answers agree.

For a small application, one service could do both checks. We separate them here to learn independent responsibilities, context boundaries, remote task lifecycles and failure isolation. In a larger company, delivery and finance may have different owners, access permissions, deployments and model choices.

| Concept | What it means | Where to see it |
|---|---|---|
| Agent | A scoped responsibility, inputs, evidence tools and reasoning behavior | `SpecialistService`, `Reasoner` |
| Coordinator | Owns the overall objective and the final completeness decision | `Coordinator` |
| Orchestration | Code deciding when work starts, joins, fails or stops | `Coordinator.execute` |
| Delegation | Giving one bounded subtask to a specialist while retaining overall ownership | `Delegator`, `A2aGateway` |
| Fan-out | Starting independent specialist tasks concurrently | Submission loop before the completion loop |
| Fan-in | Collecting results from all scheduled branches | Completion service |
| Reconciliation | Comparing overlapping facts and handling disagreements | `Reconciler` |
| A2A | A protocol for discovering and communicating with remote agents | `A2aController`, `A2aGateway` |
| Context management | Selecting the data each agent sees and limiting its lifetime | `ContextProjector`, immutable records |

An LLM is a reasoning component, not an entire agent runtime. A2A is a communication protocol, not a scheduler. Spring AI supplies the model-facing `ChatClient`; our Spring application supplies orchestration and policy.

There are two modes:

| Mode | Planning/explanations | Communication/lifecycle |
|---|---|---|
| `demo` | Deterministic, scripted Java behavior | Real A2A messages, HTTP, threads, task states and failures |
| `ollama` | Spring AI model proposal and specialist draft explanations | The same orchestration and policy controls |

The demo is a multi-agent **workflow simulator with real protocol boundaries**. It is not evidence of autonomous model intelligence. In live mode, model-backed participants have bounded responsibilities; they do not invent new agents, recursively delegate, or choose arbitrary tools.

## Lesson 2 — inspect the actual data

Open `src/main/resources/data/orders.json`. The coordinator's `ORD-1001` snapshot contains:

| Field | Value | Used by |
|---|---|---|
| `orderId` | `ORD-1001` | All participants |
| `version` | `7` | Snapshot identity |
| `trackingId` | `TRK-1` | Delivery only |
| `promisedDate` | `2026-10-20` | Delivery only |
| `asOfDate` | `2026-10-24` | Delivery only |
| `paidMinor` | `12900` | Refund only: USD 129.00 |
| `currency` | `USD` | Refund only |
| `daysLate` | `4` | Refund only |
| `deliveryState` | `IN_TRANSIT` | Refund's provisional snapshot |
| `customerEmail` | `person1@example.invalid` | Neither specialist |
| `shippingAddress` | `SYNTHETIC_PRIVATE_ADDRESS` | Neither specialist |
| `privateNotes` | `SYNTHETIC_PRIVATE_NOTES` | Neither specialist |

These are synthetic fixtures. The app does not calculate lateness from today's clock; the fixture's `asOfDate` makes exercises repeatable. Real adapters would compute/use a consistent business timestamp and enforce freshness.

The shipment service fixture says `TRK-1` is `IN_TRANSIT`, with reason “Weather delay at sorting hub”, expected arrival `2026-10-25`, source version `7`.

The fictional refund policy (`refund-v1`) says: paid amount must be positive and no more than 20,000 minor units, currency USD, at least three days late, and not already delivered. The specialist calculates provisional eligibility. This is a teaching policy, not a statement about any retailer or legal entitlement.

## Lesson 3 — plan before delegating

The REST request expresses a typed objective:

```json
{
  "orderId": "ORD-1001",
  "objective": "DELIVERY_AND_REFUND",
  "question": "Why is my order late, and can someone review a refund?"
}
```

The plan is deliberately small:

```json
{
  "delegates": ["DELIVERY", "REFUND"],
  "reason": "Delivery and policy checks are independent."
}
```

`Reasoner.plan` proposes this plan. `Coordinator.validatePlan` compares it against the objective's required specialists. It rejects missing checks, duplicates and specialists outside the requested scope. An invalid or unavailable model cannot weaken the objective; the coordinator uses a deterministic fallback and records `PLAN_FALLBACK`.

For `DELIVERY_ONLY`, only delivery is allowed. You do not always need an LLM to produce a plan: this tiny routing problem is straightforward in code. The separate model interface teaches where model-based planning can fit without giving it control over permissions.

## Lesson 4 — pass minimal context

The delivery agent gets this business context:

```json
{
  "orderId": "ORD-1001",
  "snapshotVersion": 7,
  "trackingId": "TRK-1",
  "promisedDate": "2026-10-20",
  "asOfDate": "2026-10-24"
}
```

The refund agent gets:

```json
{
  "orderId": "ORD-1001",
  "snapshotVersion": 7,
  "paidMinor": 12900,
  "currency": "USD",
  "daysLate": 4,
  "deliveryState": "IN_TRANSIT",
  "policyVersion": "refund-v1"
}
```

Read `ContextProjector.project`. It explicitly creates a `DeliveryContext` or `RefundContext`. It does not serialize the full order and remove a few secret fields afterward. This allowlist approach means adding a new field to `OrderSnapshot` does not automatically expose it to specialists.

The contexts are wrapped in `WorkOrder`, which adds `schemaVersion`, `runId`, `skill` and `deadlineEpochMs`. Operational correlation is separate from business evidence. A `traceparent` HTTP header is also propagated and recorded in remote task metadata. It is a diagnostic identifier, never an authorization credential.

The original customer question goes only to the coordinator planner. Specialists receive neither the customer conversation nor the full order. Their explanation prompt contains only their own validated facts and evidence references. The app has no global chat memory or cross-customer message history.

Context management includes four different concerns:

| Concern | This lab's approach |
|---|---|
| Business facts | Typed allowlisted projection |
| Conversation/task identity | Remote `contextId` and `taskId`; coordinator `runId` links them |
| Model context | A fresh role-specific prompt for each call; no previous chat history |
| Lifetime/budget | Request deadline, bounded fields, bounded model output and bounded stored-task count |

No context ID proves a caller is entitled to an order. Production code must derive access rights from authenticated identity and enforce them at every service.

## Lesson 5 — fan out, then wait

Find the two loops in `Coordinator.execute`:

```java
// Simplified excerpt: all independent work is submitted before we wait.
for (Skill skill : plan.delegates()) {
    WorkOrder work = ContextProjector.project(order, skill, runId, deadline);
    completion.submit(() -> gateway.investigate(work, canceled, trace));
}

// Actual implementation also enforces a bounded join and retains each result.
while (workRemains) {
    AgentResult result = completion.poll(...).get();
    results.add(result);
}
```

Sequential code would send delivery, wait for delivery, then send refund. Here each branch starts independently. The Java test uses a latch to prove that both branches enter before either returns. This is stronger than guessing concurrency from a fast total response time.

There are separate bounded pools for coordinator work, remote delegation and specialist execution. If a coordinator blocks waiting for children in the same exhausted pool that must run those children, work can starve. Separate pools make the ownership of waiting work visible.

The refund branch uses the supplied snapshot, so it can run concurrently with the shipment lookup. Its result is provisional until reconciliation. If a real policy requires the latest delivery evidence first, model that dependency and run refund **after** delivery, or perform a bounded second policy check on the new snapshot. Parallel execution is correct only when the work is independent under the chosen consistency model.

## Lesson 6 — what A2A adds to the HTTP call

For each branch, `A2aGateway`:

1. Fetches the configured agent's card.
2. Checks the advertised protocol version, skill and exact endpoint against local configuration.
3. Sends a `WorkOrder` as an A2A `DataPart` with `SendMessage`.
4. Receives a remote task ID and a remote context ID.
5. Polls `GetTask` within the remaining budget.
6. Reads a completed artifact or records an explicit non-success outcome.
7. Uses `CancelTask` on cancellation/time budget exhaustion when a task ID is known.

An agent card is useful discovery metadata, but its contents do not grant permission to call a new URL. The coordinator never follows a model-generated endpoint or an unexpected URL in a returned card.

The specialist task runtime handles submission, working, completion, failure, input-required and cancellation. A successful HTTP response to `SendMessage` can mean “task accepted”, not “investigation complete”.

See the [wire guide](A2A-WIRE-GUIDE.md) for full request examples and the distinction between protocol messages and our application payload.

## Lesson 7 — inspect a finding

The delivery artifact contains a structured `Finding`, conceptually:

```json
{
  "skill": "DELIVERY",
  "orderId": "ORD-1001",
  "snapshotVersion": 7,
  "facts": {
    "deliveryState": "IN_TRANSIT",
    "reason": "Weather delay at sorting hub",
    "eta": "2026-10-25"
  },
  "evidence": [
    {"id":"shipment:TRK-1","source":"shipment-service","version":"7"}
  ],
  "draftExplanation": "Shipment status: IN_TRANSIT. Reason: Weather delay at sorting hub.",
  "reasoningMode": "DEMO_SCRIPTED"
}
```

`FindingVerifier` checks identity, snapshot version, required fact keys and provenance references before the coordinator accepts the result. A valid JSON response is not enough: a finding about the wrong order must be rejected.

The explanation is separate from structured facts. In Ollama mode it is marked `OLLAMA_DRAFT_UNVERIFIED`. The LLM cannot change the structured eligibility calculation or issue a refund. This separation makes model behavior easier to evaluate and limits the damage from an inaccurate explanation.

These checks do not prove that an upstream shipment service is correct, or that an LLM's prose is faithful. Source authority/freshness checks and semantic evaluation are separate concerns.

## Lesson 8 — aggregate, reconcile and verify completeness

Aggregation puts the findings together. Reconciliation asks whether they can be used together. Completeness asks whether every required check produced usable evidence.

For `ORD-1004`, the refund branch uses order snapshot 7, which says `IN_TRANSIT`. The shipment service has version 8 and says `DELIVERED`. The coordinator keeps both pieces of provenance and returns `NEEDS_REVIEW`. It does not average the answers, vote between agents or ask an LLM to hide the disagreement.

A production continuation could refresh the order snapshot and re-run policy on it, with an iteration limit and a new evidence version. This lab instead makes the conflict visible and requests human review, avoiding an unbounded correction loop.

Completeness is measured against the original typed objective, not the list of agents that happened to finish. For `DELIVERY_AND_REFUND`, the required set is always `{DELIVERY, REFUND}`.

| Usable results | Conflict/input condition | Investigation result |
|---|---|---|
| Both | No conflict | `COMPLETED` |
| One | Other failed/timed out/unavailable | `PARTIAL` |
| Any | Specialist needs missing input | `NEEDS_INPUT` |
| Both | Shared fact disagrees | `NEEDS_REVIEW` |
| None | Both failed/unavailable | `FAILED` |
| Any | User canceled active run | `CANCELED` |

No absent result is interpreted as “no risk” or “policy passed”. `humanReviewRequired` stays true even for a complete investigation.

## Lesson 9 — partial failure and cancellation

Try `ORD-1002`. The delivery fixture deliberately takes ten seconds, while demo runs have a 2.5-second budget. The refund finding remains in the report, and delivery is listed as missing.

`A2aGateway` converts failures into `AgentResult` values rather than letting one thrown exception destroy the whole fan-in operation. Outcomes distinguish `FAILED`, `TIMEOUT`, `UNAVAILABLE`, `INPUT_REQUIRED`, `INVALID_RESULT` and `CANCELED`.

Cancellation has two boundaries:

- The coordinator immediately marks the local run canceled. Later results cannot change it to completed.
- The gateway attempts a remote `CancelTask`. Acknowledgment is recorded separately. An already-completed task or unreachable server may make cancellation unconfirmed.

Canceling a Java future is not proof that a remote operation stopped. A model server can continue computation after a local timeout. The runtime discards late results and bounds local workers, but it cannot undo side effects in another system. This example avoids side-effecting tools altogether.

The remote runtime allows one follow-up message on an `INPUT_REQUIRED` task. Supply its `taskId`, its `contextId`, the same application `runId` and a corrected context. You can inspect this in `TaskEngineTest.missingInputCanResumeTheSameTaskAndContext`. The coordinator does **not** automatically resume an already-finished `NEEDS_INPUT` investigation; it reports the gap. Automatic continuation is a next lesson, not a hidden feature.

## Lesson 10 — understand idempotency and memory

| Identifier | Purpose | Does not mean |
|---|---|---|
| `X-Request-Id` | Deduplicate an application investigation request | Authenticated customer identity |
| `runId` | Link work under one coordinator investigation | A remote A2A task ID |
| JSON-RPC `id` | Match one request/response | Business idempotency |
| A2A `messageId` | Identify a logical message; this lab deduplicates it | Universal exactly-once execution |
| A2A `taskId` | Identify work owned by one specialist | Global workflow state |
| A2A `contextId` | Group a conversation on that remote agent | Permission or guaranteed shared memory |

The two specialists generate different task IDs and context IDs. The application run ID connects them. The coordinator retains only the order snapshot, plan, validated findings, decision and action trace needed for this run. Specialists retain only their scoped task data.

All stores are in memory, capped at 500 entries per process by default. There is no eviction, durable replay, distributed lock or recovery after restart. At capacity the lab rejects additional work instead of growing indefinitely. Restarting clears the local lab. Production idempotency needs a persisted unique key, a request hash and transactional task updates.

## Lesson 11 — where Spring AI is used

Read `LabConfiguration` and `OllamaReasoner` after the orchestration code. Each process constructs its own `ChatClient` from its configured Ollama model. No shared chat-memory advisor is installed.

The coordinator uses a planning prompt and strict JSON parsing. Specialists use another prompt to explain structured evidence. Fixed source lookups are code-invoked read tools in this lesson; they are **not** an autonomous `@Tool` selection loop. This keeps the essential orchestration concepts visible. A later exercise can add bounded tool selection without changing the A2A contract.

`numCtx=4096` configures the example model context, while `numPredict=400` caps requested output. Neither is a quality score or a latency guarantee. Live model requests have 2-second connection and 15-second read timeouts with no automatic retry. Transport cancellation is cooperative, so a blocking model call may outlive the business deadline until its transport timeout; its result is then discarded.

Start one process yourself to learn per-agent configuration (after building):

```bash
java -jar target/spring-a2a-orchestration-lab-1.0.0.jar \
  --lab.role=delivery --server.port=8081 \
  --lab.public-url=http://127.0.0.1:8081 \
  --lab.mode=ollama --lab.model=YOUR_INSTALLED_MODEL \
  --lab.ollama-url=http://127.0.0.1:11434 \
  --lab.run-timeout-ms=60000 --lab.demo-faults=false
```

Use the launcher first; direct startup is optional. An agent can use a different model from the coordinator because A2A carries the task contract rather than model internals.

## Lesson 12 — evaluate actions as well as answers

An apparently correct report can still come from an unacceptable trajectory: skipping a required agent, sending excess data, accepting the wrong order's result, or finishing before reconciliation.

The tests check this partial order for each required specialist: validated plan, projected context, delegation, result. They then require all branch results before reconciliation, completeness checking and finishing. Delivery and refund can interleave freely.

| Evaluation layer | Tests/examples | What it proves |
|---|---|---|
| Context/policy components | Projection, plan constraints, evidence IDs, reconciliation | Contract and deterministic policy behavior |
| Runtime | Task transitions, idempotency, follow-up, cancellation race | In-memory lifecycle semantics |
| Trajectory | Parallel latch and event ordering assertions | Acceptable action order and real fan-out |
| Protocol | Official SDK client against a real Spring server | Interoperability for the implemented subset |
| Provider contract | Spring AI/Ollama against HTTP stub | Prompt/options/response wiring |
| Packaged application | Three JVMs, failed source, stopped process, timeout | End-to-end deterministic behavior |
| Semantic quality | Not measured here | Needs model outputs and human-labelled examples |

The six fixture scenarios are an author-labelled starting dataset. To measure live planning/explanations, have reviewers label required checks, correct facts, omissions, evidence support and acceptable actions. Score these separately; a judge's fluent approval does not replace deterministic privacy/lifecycle assertions.

## Suggested reading order and exercises

Read these source files under `src/main/java/com/example/agents`:

1. `Contracts.java` and the three data files.
2. `ContextProjector.java`.
3. `Coordinator.java` and `Reconciler.java`.
4. `SpecialistService.java` and `FindingVerifier.java`.
5. `A2aGateway.java`, `A2aController.java`, `TaskEngine.java`.
6. `Reasoner.java`, `OllamaReasoner.java`, `LabConfiguration.java`.
7. Tests with the corresponding names.

Exercises with observable results:

1. Request `DELIVERY_ONLY`. Confirm there is no refund delegation in the trace.
2. Add `vipStatus` to an order fixture. Confirm it does not appear in either specialist payload until explicitly added to a projection.
3. Compare `ORD-1001` and `ORD-1004`. Explain why “two successful tasks” does not always mean “safe to recommend a refund”.
4. Stop the refund process. Confirm delivery evidence is still returned, and refund is named in `missingSkills`.
5. Supply a malformed model plan in `CoordinatorTest`. Confirm the fallback still schedules every required specialist.
6. Inspect the follow-up test for a missing tracking reference. Distinguish resuming a remote task from resuming a coordinator investigation.
7. Add a third read-only specialist only after defining its required context, output schema, failure policy and completeness rule. An extra `ChatClient` alone is not an agent architecture.
