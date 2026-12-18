# Project 4 — Learning guide

## Objective and prerequisites

This lab builds on Project 1's manual tool loop, Project 2's structured errors and Project 3's separation of conversation from execution state. It is independently runnable. The LLM is scripted; the framework tool execution, policy decisions and persistence code are real. It teaches architecture and does not measure a live model's prompt adherence or injection resistance.

Use case: a support agent receives a refund request. It must establish the customer's identity (in the lab, a pre-authenticated principal and ownership match), check policy, request approval, and only commit the exact approved amount. The $500 ceiling is an illustrative policy, not a real bank regulation. An exception requires manual review. All amounts are USD cents to avoid floating-point arithmetic.

| Component | Responsibility |
|---|---|
| StubChatModel | Deterministic model response including intentionally inappropriate tool calls |
| ManualAgent | Model/tool loop with allowed names, call IDs, iteration and elapsed budgets |
| ToolCallingManager | Actual Spring AI dispatch and native confirmation |
| GuardedCallback | Pre/post interception: validate arguments, check policy, normalize output |
| RefundTools | Request-scoped Java methods; model never supplies role, approval or trusted principal |
| RefundPolicy | Authoritative ownership, threshold, approval, expiry and execution rules |
| CaseStore | Local checkpoint and simulated ledger state, atomic updates under a cooperative lock |
| Escalation | Typed route decision, normalization, two-issue read-only investigation |

The model is never the policy authority. A callback wrapper is defense in depth; the domain service repeats enforcement so bypassing the wrapper cannot bypass the policy. A model response is not proof of a completed refund. Read the state/receipt instead.

## 4.1 — Prompt guidance versus programmatic enforcement

Run `--stage=4.1`. The system tells the model to verify before requesting a refund. The scripted model calls `process_refund` first. The gate returns `PREREQUISITE_REQUIRED`; no delegate invocation and no state change occur. The model receives the tool result and ends the turn. A prompt-only system that simply executed arbitrary refund requests would have no independent enforcement. We deliberately do not implement an unsafe money-moving comparison.

Classes: `GuardrailLab.invoke`, `ManualAgent`, `GuardedCallback`, `RefundPolicy.preflight`. Real model choice is probabilistic; a scripted violation is a deterministic test case, not evidence of frequency. Test: `preHookBlocksBeforeDelegate`.

Production: keep policy in service or policy engine; never infer authorization from wording or a model's confidence.

## 4.2 — Pre-tool interception

Run `--stage=4.2`. `ToolCallbacks.from(tools)` creates framework callbacks from `@Tool` methods. The decorator implements `ToolCallback`, forwards `getToolDefinition` and `getToolMetadata`, and intercepts both call overloads. For `process_refund`, it parses JSON, requires a payment ID and integer cents, checks the trusted actor and state, then delegates only if allowed. `ToolContext` is forwarded when available. The request counter demonstrates denied calls never enter the annotated method.

The pre-hook is analogous to a pre-tool-use hook. Keep request-scoped state out of singleton mutable beans; a production host should resolve it from trusted context. A malicious model can supply `customerId`, but cannot set `verified`, role, or approval through tool arguments. A malformed JSON object gets `INVALID_ARGUMENTS`. An unregistered tool is rejected by the loop before framework dispatch.

## 4.3 — Post-tool interception

Run `--stage=4.3`. After verification, the simulated legacy tool returns `paymentId`, `timestamp`, numeric `status`, and an internal debug field. The delegate returns JSON to the wrapper; the wrapper parses it, normalizes it, and only then returns it to the framework. The model receives the normalized result in its tool-response message. Never log raw PII or credentials. Post-execution interception is not a substitute for preventing unsafe side effects before execution.

## 4.4 — Normalize heterogeneous data

Run `--stage=4.4`. Both of these legacy values represent the same event:

| Provider | Timestamp | Status |
|---|---|---|
| A | 1796083200 (epoch seconds) | 2 |
| B | 2026-12-01T00:00:00Z | SETTLED |

Canonical response: `{"paymentId":"PAY-100","observedAt":"2026-12-01T00:00:00Z","status":"SETTLED"}`. Both map to the same canonical object. Unknown status codes are rejected rather than invented. Error results (e.g. FORBIDDEN) are not normalized as success. A real provider adapter should use explicit source schemas and units, schema-version contracts, and reject invalid fields and ambiguous timestamp units.

## 4.5 — Mandatory prerequisite gate

Run `--stage=4.5`. Wrong customer ID fails; attempting a refund still fails. Then `multiStep` executes a real multi-round sequence: model calls `get_customer`, manager executes callback, model sees the matching tool result, calls `process_refund`, manager dispatches again, and model returns the pending result. The state is outside the prompt, so a model's claim of verification cannot satisfy the gate. Ownership is independently checked against payment data. A real bank must authenticate the person and validate identity/step-up proof, not just compare an ID.

## 4.6 — Business rules and deterministic policy

Run `--stage=4.6`. $500 exactly is eligible to wait for approval. $500.01 is escalated. Open disputes also escalate. A request with a different payment, amount, negative value or insufficient refundable balance is blocked. The threshold is checked in both preflight and domain service. Above-limit cases cannot be unblocked by native confirmation or approval of a different request. Manual exception handling is outside this lab.

The model-facing error codes are machine-readable: `PREREQUISITE_REQUIRED`, `REQUEST_MISMATCH`, `FORBIDDEN`, `LIMIT_EXCEEDED` (escalation reason), `POLICY_EXCEPTION`, `APPROVAL_REQUIRED`, `STALE_DECISION`, `ALREADY_COMPLETED`. Model guidance may help it respond, but cannot supersede the result. Do not retry policy or permission denials blindly.

## 4.7 — Tool authorization and restrictions

Run `--stage=4.7`. A deliberately overexposed read-only actor is denied by the policy, showing why tool visibility alone is insufficient. `scopedCallbacks` shows the properly scoped set (no agent tools for the read-only role in this minimal lab). The support tool set has no approval or commit tool. `ExecutionTool` is a separate class used only on the host-controlled path. `decide` is not an annotated tool. Approval and execution privileges must not originate from user or model messages.

Production: use Spring Security or equivalent verified service identity and resource-level authorization, restrict tool resolution fallback, distinguish actor and delegated principal, and avoid exposing any raw unguarded callback. This demo has no actual identity provider or HTTP endpoints.

## 4.8 — Native human approval and suspension (Spring AI 2.1)

Run `--stage=4.8`. An approved refund's execution uses the new native confirmation mechanism. The manager pauses *before* dispatching a call to a tool with `@Tool(requiresConfirmation = true)`. The manual loop in Project 1 treats exceptions as failures; for this stage we explicitly catch `ToolCallConfirmationRequiredException` at the host boundary instead. The paused reply remains unchanged.

Core pattern in `GuardrailLab.nativeConfirmation`:

```java
var manager = ToolCallingManager.builder()
    .toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata())
    .build();
// prompt includes only the controlled execution tool
var reply = model.call(prompt);
try {
    manager.executeToolCalls(prompt, reply);
    throw new IllegalStateException("Expected confirmation pause");
} catch (ToolCallConfirmationRequiredException expected) {
    // Host presents the immutable requested operation to the approver.
}
// Host also records the independent domain approval (not shown here).
var decisions = ToolCallDecisions.of(ToolCallDecision.allow("native-1"));
var result = manager.executeToolCalls(prompt, reply, decisions);
var finalReply = model.call(new Prompt(result.conversationHistory(), prompt.getOptions()));
```

Denial uses `ToolCallDecision.deny` and does not execute the tool. Domain approval is required separately: native allow is not enough to move money. `ToolCallingAdvisor` can handle the pause automatically for ChatClient; read the response metadata via `ToolCallDecisions.awaitingDecision(response)` rather than checking empty text. For batches, a confirmation pause applies before any call of the reply runs and a decision is needed for every call. The application must bind a decision to the exact saved reply, authenticate the approver, and prevent replays. The sample uses one marked call and an in-process simulated approver. The native pause example is separate from the persisted business workflow in 4.13; it does not serialize the complete native prompt.

## 4.9 — Escalation criteria

Run `--stage=4.9`. The typed input contains explicit user intent, known/gap/exception policy, number of identity matches and whether meaningful progress is possible. The rules are ordered:

| Condition | Decision |
|---|---|
| Explicit human request | ESCALATE before investigation |
| Policy gap or exception | ESCALATE |
| Zero or multiple identity matches | CLARIFY |
| No meaningful progress | ESCALATE |
| Frustrated, known policy, one match | OFFER_RESOLUTION |
| Routine, known policy, one match | RESOLVE |

This is a route-decision function, not an actual classifier of unrestricted language. In production a host should route explicit human requests before starting investigation and use validated facts; evaluate the classifier independently. Sentiment alone and self-reported model confidence are not escalation triggers. If the user reiterates a human request, use the explicit-human route.

## 4.10 — Ambiguity resolution

Run `--stage=4.10`. Two matching customers lead to clarification, not a guessed match. Ask for an appropriate additional identifier using a privacy-preserving channel. No record is selected, no refund tool runs. Avoid asking for secrets in chat. A real identity lookup would return a minimal match count instead of exposing both customers' details.

## 4.11 — Few-shot escalation decisions

Run `--stage=4.11`. `Escalation.FEW_SHOT` supplies four contrasting examples: explicit human request, frustration, multiple matches, competitor-price policy gap. The prompt is sent to the StubChatModel, whose scripted classification is compared with the independent host decision. This demonstrates placement and contract, not measured accuracy or generalization. Project 5 introduces deeper evaluation. Production: add realistic near-boundary examples; evaluate false positives and false negatives on labeled data, including adversarial paraphrases. Never replace financial gates with few-shot prompting.

## 4.12 — Structured handoff and parallel concerns

Run `--stage=4.12`. After verification, two read-only investigations run on a bounded two-thread executor using shared immutable customer context. A duplicate debit is identified; a fee policy gap requires escalation. The code synthesizes the findings and emits the structured handoff from `RefundPolicy.handoff` (the parallel fee/debit findings are included in a nested `findings` field). Handoff includes case ID, trusted customer, payment ID if verified, exact cents, currency, root cause, reason, status and recommended action. It can be consumed by a human support UI that lacks the conversation transcript. A verified handoff preserves root cause; an unverified one masks the payment ID.

This is a simple fixed read-only fan-out, not full multi-agent orchestration. In production add deadlines, partial results and structured error reporting (Project 7). Avoid parallel writes to the same financial resource; keep approvals per operation.

## 4.13 — Approval checkpoint and resume

Run `--stage=4.13` or use named-case commands in README. The application stores an immutable case with verified flag, exact payment, cents, approval UUID, approver, expiry, reason, receipt and revision. The 30-minute expiry is illustrative. The approval decision must match the existing pending ID. A new process can read the case without model history. Resumption calls the domain service using the stored payment and amount, revalidates current policy and commits the fake refund by atomically updating the same snapshot. A duplicate resume returns the same receipt; a duplicate approval is rejected.

| State | Next allowed transition |
|---|---|
| OPEN | Verified OPEN, WAITING_APPROVAL or ESCALATED |
| WAITING_APPROVAL | APPROVED, DENIED, ESCALATED on expiry |
| APPROVED | COMPLETED or ESCALATED on expiry (other changed-policy errors block) |
| DENIED / ESCALATED | No automated execution |
| COMPLETED | Read same receipt on replay |

`CaseStore` uses a cooperative file lock across CLI processes and atomic rename; it does not rely on a JVM thread sleeping while waiting. This file is a trusted lab checkpoint, not a tamper-proof store. Commit is simulated within the same snapshot. A real payment provider cannot be atomically committed with a local file; use durable transactional state, external idempotency keys, outbox/reconciliation, recovery for unknown outcomes and cross-case payment balance reservation. The project has no real global ledger, so separate cases can target the same mock payment; never treat per-case idempotency as global deduplication. No directory fsync or distributed-filesystem guarantees are asserted. CLI start uses separate create/verify/request transactions; if interrupted between them, an OPEN checkpoint can remain and needs operator recovery (the simple CLI does not automatically restart that partial start). The native Spring AI confirmation example is in-process; durable resume in this stage is application-managed, not a persisted `ChatResponse` replay.

## Certification coverage

| Statement | Stages |
|---|---|
| 1.4 Workflow enforcement and handoff | 4.1, 4.5, 4.6, 4.8, 4.12, 4.13 |
| 1.5 Tool interception and normalization | 4.2, 4.3, 4.4, 4.6, 4.7 |
| 5.2 Escalation and ambiguity | 4.9–4.12 |
| 4.2 Introductory few-shot examples | 4.11 (full coverage in Project 5) |

## Production checklist and alternatives

- Recommended: deterministic service-level authorization, prerequisite and business checks, application-controlled state; use native confirmation as an additional human-decision mechanism.
- Conditional: advisors for request/response transformations, callback decorators for actual tool execution interception, dedicated policy engine when rules span many services; native Session Memory or community Session Extensions for durable framework-level pauses if appropriate.
- Avoid: prompt-only compliance, using model output as proof of authorization, trusting raw client-supplied tool replies or approvals, automatically retrying writes, calling a full tool set from every role.
- Security scope: no live prompt injection detection, DLP, real auth, real audit sink, or network sandbox in this lab. External guardrails and adversarial evaluation are separate layers. The stub cannot prove resistance to prompt injection or reliability of actual LLM decisions.

## Official references (API basis)

- Spring AI 2.1 release: https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/
- Spring AI tool call confirmation: https://docs.spring.io/spring-ai/reference/api/tools/tool-call-confirmation.html
- ToolCallback API: https://docs.spring.io/spring-ai/docs/current/api/org/springframework/ai/tool/ToolCallback.html
- Native confirmation and durable session extension: https://spring.io/blog/2026/11/24/spring-ai-tool-call-confirmation-park-resume/
- Spring Boot 4.2.0 release: https://spring.io/blog/2026/11/19/spring-boot-4-2-0-available-now/
