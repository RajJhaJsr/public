# P13 - Production operations

Use case: ClaimDesk runs all day on every claim. Each claim goes through four agents: triage, coverage and
history (these two in parallel), then an assessor. The team needs four things. They need to **see** what happened
(traces), and to know **what it costs** (metrics and a budget). They need to **survive the model API having a bad
day** (retries, timeouts, a fallback model). And they need to **pay less** (model tiering, prompt caching, and the
batch API for the overnight document extraction nobody waits for).

```
mvn test -Dtest=P13*
mvn test -Dtest=P13OperationsTest#stage3*
```

## What you'll learn

- **Tracing.** Spring AI emits a Micrometer **observation** for every ChatClient call, advisor, tool call and model call. With a parent passed explicitly across threads, one claim becomes **one trace tree**, parallel subagents included.
- **Metrics.** Tokens, cost per agent and per model, latency and error counts. **Cost per claim** goes in a ledger, not a metric tag. A **budget guard** stops a run *before* the call that could take it over its limit.
- **Model API failures.** 429 (rate limited), 529 (overloaded) and timeouts are worth retrying: exponential **backoff with jitter**, a limited number of attempts, then a **fallback model**. Every attempt shows in traces and metrics.
- **Model tiering and prompt caching.** A cheap model triages and its verdict picks the assessor's model. A **stable prefix first** (tools, system prompt, policy text) lets repeat calls read from cache. Put the claim id first and nothing matches.
- **Batch processing** for work nobody waits for. About half price, results within 24 hours, results in **any order** (match by `custom_id`). Resubmit **only the failures**, and split the ones that are too long. No tool loops inside a batch. Test the prompt on a sample first.

## The concept in 2 minutes

```
                       ObservationRegistry (one per app)
                                   |
   claimdesk.run claim=CLM-1010 ---+--- handlers, all called for every observation:
   +- claimdesk.agent triage            TraceTreePrinter    -> the tree below (a tracing backend in production)
   |  `- spring.ai.chat.client           CostMeter           -> tokens x price -> claimdesk.llm.cost.usd {model, agent}
   |     `- spring.ai.advisor            ChatModelMeter...   -> gen_ai.client.token.usage (Spring AI)
   |        `- gen_ai.client.operation   DefaultMeter...     -> a timer per observation name (Micrometer)
   +- claimdesk.agent coverage  (virtual thread: parent passed explicitly)
   |  `- ... spring.ai.tool [check_coverage] ...
   +- claimdesk.agent history   (virtual thread)
   `- claimdesk.agent assessor  [mock-opus, because triage said HIGH]

   ChatClient -> advisors -> ResilientChatModel -> MockChatModel ("the provider")
                             attempt 1 --429--> wait 10-20 ms --> attempt 2 --529--> wait 20-40 ms --> attempt 3
                             still failing? -> fallback model;  no answer in 500 ms? -> abandon, retry
```

Where to save money, from the stage 5 report (10 claims, 4 agents each):

| Run | Cost | vs baseline |
|---|---|---|
| baseline: strongest model everywhere, no cache | $0.20788 | 100% |
| model tiering | $0.09171 | 44% |
| caching, stable prefix first (SIMULATION) | $0.09920 | 48% |
| caching, claim id first (the bug) | $0.19141 | 92% |
| tiering + caching | $0.03451 | 17% |
| overnight extraction: batch vs normal API (stage 4) | $0.00559 vs $0.01118 | 50% |

## How it maps to Spring AI

| Idea | Here | Spring AI 2.1 / Micrometer |
|---|---|---|
| Observe ChatClient, advisors, tools | `ClaimOpsRun.agent` | `ChatClient.builder(chatModel, observationRegistry, null, null)` (the conventions may be null). The builder also gives its auto-added `ToolCallingAdvisor` a `ToolCallingManager` with the same registry. Names: `spring.ai.chat.client`, `spring.ai.advisor`, `spring.ai.tool` |
| Observe the model call | `ResilientChatModel.attempt` | **Provider** ChatModels emit `gen_ai.client.operation` themselves, via `ChatModelObservationDocumentation.CHAT_MODEL_OPERATION.observation(..)` with a `ChatModelObservationContext`. The mock emits nothing, so the wrapper emits one per attempt, the same way |
| Print a trace | `TraceTreePrinter` | your own `ObservationHandler<Observation.Context>`. The parent comes from `context.getParentObservation()`. In production, Micrometer Tracing + an OpenTelemetry bridge turn observations into spans |
| Parent across threads | `.parentObservation(run)` | the *current* observation is thread-local. A virtual thread has none, so without it the subagent starts its own trace (stage 1 experiment) |
| Token metrics | `Ops.create` in the test | `ChatModelMeterObservationHandler(meterRegistry)` writes `gen_ai.client.token.usage` (tag `gen_ai.token.type`: input / output / total) |
| Latency metrics | `Ops.create` | Micrometer's `DefaultMeterObservationHandler`: one timer per observation name |
| Cost metric, budget | `CostMeter`, `CostMeter.BudgetGuard` | **not in Spring AI 2.1**: a small handler plus a `CallAdvisor` at order 0. That is inside the tool loop, below `ToolCallingAdvisor` (HIGHEST_PRECEDENCE + 300) |
| Retries, fallback | `ResilientChatModel` | provider modules retry transient HTTP errors themselves (in 2.0.x through `spring-ai-retry`: `RetryUtils`, `TransientAiException` / `NonTransientAiException`). A fallback model across providers is yours to build |
| Per-call model | `ModelTierRouter` | `.options(ChatOptions.builder().model(..).maxTokens(..))` per request, as in P08 |
| Prompt caching | `CostMeter.cachedPrefix` (SIMULATION) | provider specific. The Anthropic module (not used here) has `AnthropicCacheOptions`, `AnthropicCacheStrategy` and `AnthropicCacheTtl` in 2.1.0 |
| Batch API | `MockBatchClient`, `OvernightExtraction` | **not in Spring AI 2.1**: there is no batch abstraction for chat, so this is a small plain-Java version shaped like Anthropic's Message Batches |

## Stage walkthrough

### Stage 1 - observations printed as a trace tree for a multi-agent run

`mvn test -Dtest=P13OperationsTest#stage1*`. Two claims, CLM-1004 (routine) and CLM-1010 (under investigation).
Expected: two trees. Each tree has four `claimdesk.agent` nodes, with coverage and history marked `(virtual
thread)`. Coverage shows model call → `spring.ai.tool [check_coverage]` → model call. History shows two tool calls.
CLM-1004's assessor runs on `mock-sonnet` and CLM-1010's on `mock-opus`.

Breakpoint: `TraceTreePrinter.onStart`. For the coverage agent's `spring.ai.chat.client`, look at
`context.getParentObservation()`: it is the agent's observation, current on that virtual thread.

Change and predict: in `ClaimOpsRun.agent`, delete `.parentObservation(run)`. Prediction: 6 roots instead of 2.
Coverage and history become trees of their own, with no claim attached. Triage and the assessor still nest,
because they run on the main thread inside `run.openScope()`. (Verified: "expected: 2 but was: 6".)

### Stage 2 - cost metrics and the budget guard

Ten claims, then the metrics:
- token counters per model and type
- `claimdesk.llm.cost.usd` per model and agent (coverage on sonnet is the biggest line: it reads the policy wording)
- the latency timer
- cost per claim: about $0.008 routine, $0.011 for HIGH claims

Then a desk with a **$0.01 per-claim budget**. CLM-1004 finishes at $0.00815. CLM-1010 stops before its opus
assessor: "spent $0.00575 + next call up to $0.00678 > limit $0.01000". The claim then goes to a person, which is
what a budget stop should mean.

Breakpoint: `CostMeter.BudgetGuard.adviseCall`. The worst case is the input estimate plus `maxTokens` of output.

Change and predict: set the limit to 0.008. Prediction: CLM-1004 stops too, before its sonnet assessor. Spent
before it is ~$0.0058, plus a worst case of ~$0.0033, comes to more than $0.008. Then set `maxTokens(400)` with the
$0.01 limit. Prediction: even routine claims stop, because a generous `max_tokens` makes every worst case expensive.

### Stage 3 - retries with backoff, timeout and fallback, driven by FaultInjector

- **3a**: `failNext("model-api/mock-haiku", 429, 529)`. Retries after ~17 ms and ~33 ms, then OK.
- **3b**: a TIMEOUT makes the call hang for 10 s. The wrapper stops waiting at 500 ms, and the claim finishes in
  about 540 ms.
- **3c**: haiku is down for good. Each haiku call (triage, plus history's three) tries 3 times, then falls back to
  `mock-sonnet`. The trace shows three `ERROR TransientModelException` model calls, then a sonnet call.
  `claimdesk.llm.errors` = 15.

Breakpoint: `ResilientChatModel.withRetries`, on the `catch (TransientModelException e)` branch.

Change and predict: set `maxAttempts` to 1 in `Policy.defaults()`. Prediction: nothing retries. Each failure goes
straight to the fallback model, so every claim still finishes, at a higher price. The 529 queued for 3a's second
attempt now hits the next haiku call (history's), which also falls back. Errors drop to 7 (2 + 1 + 4), with 7
fallbacks. (Verified. The backoff assertions then fail with an empty list, as they should.)

### Stage 4 - a batch run: custom_id, partial failures, resubmitting only failures

- **4a.** The vague prompt v0 gets prose back on all 3 sample documents. The precise v1 gets 0 problems. Ten
  thousand documents with v0 would all fail, and you would find out tomorrow.
- **4b.** Eleven documents (DOC-5001..5010 plus the long DOC-9001). In round 1, 8 succeed, in shuffled order.
  DOC-5004 is `overloaded_error`, DOC-5007 has `expired`, and DOC-9001 is `prompt is too long`.
- **Round 2** sends only DOC-5004, DOC-5007, DOC-9001#1 and DOC-9001#2. All succeed, and the two parts merge into
  one result (INVOICE, 3,000.00). Requests sent: 15, not 22.
- **Cost**: $0.00559 against $0.01118 on the normal API.
- **Tools**: a request carrying tools is refused.

Breakpoint: `OvernightExtraction.run`, where `retry` is filled. It is keyed by `custom_id`, never by position.

Change and predict: set `MAX_REQUEST_TOKENS` to 2000. Prediction: the halves (~2,100 tokens) are still too long.
A third round splits them again (`DOC-9001#1#1` ...), and the merge still finds INVOICE and 3,000.00.

### Stage 5 - cost report: caching (SIMULATION) and model tiering vs baseline

The five rows in the table above. Tiering alone cuts cost to 44%: triage and history run on the cheap model, and
the routine assessors on sonnet. Caching alone cuts it to 48%. The policy wording (~1,100 tokens) is written once
per agent role and model, then read at 0.1x. With the claim id at the top of the system prompt, it is 92%. Only the
second round trip inside one tool loop hits, and every claim pays the 1.25x write again. Triage's short prompt is
below the minimum cacheable length, so it is never cached.

Breakpoint: `CostMeter.cachedPrefix`.

Change and predict: raise the minimum from 512 to 2048 tokens. Prediction: the ~1,100-token prefix no longer
qualifies, and row 3 costs the same as row 1. This is what happens on models with a higher minimum.

## Common mistakes and how the code avoids them

| Mistake | What happens | Here |
|---|---|---|
| Starting subagents on new threads without a parent | the trace falls apart into pieces with no claim attached | `.parentObservation(run)` |
| Claim id or user id as a metric tag | one time series per claim, so the metrics backend falls over | claim on the trace (high cardinality) and in the ledger; metrics carry only model and agent |
| Budget checked after the call, or only once per run | the run is already over the limit when you notice | worst case checked *before* each round trip, inside the tool loop |
| Retrying everything | a bad request is retried forever and never succeeds | only `TransientModelException` (429, 529, timeout) retries; anything else fails at once |
| Retrying in lockstep | every client hits the recovering API at the same moment | exponential backoff with jitter (half fixed, half random) |
| No timeout | one hung call holds a thread and a user for minutes | `future.get(timeout)`, then abandon |
| Dynamic text at the top of the prompt | no cache hits, and every write costs 1.25x | stable parts first: role, then policy wording; the claim goes in the user message |
| Matching batch results by position | results arrive in any order, so documents get each other's data | keyed by `custom_id` |
| Resubmitting the whole batch | you pay again for what already worked | only failures; too-long ones are split, not resent as they were |
| A user-facing request in a batch | the answer may come tomorrow | batch only for overnight extraction; claims use the normal API |

## Real model vs this mock (SIMULATION notes)

- **Model observations.** A real provider ChatModel emits `gen_ai.client.operation` itself, with more key values
  (request model, response model, token counts). Here the resilience wrapper emits them, so retries show as
  separate observations. With a real provider you would see both its observation and your wrapper's.
- **Faults.** Real 429s come with a `retry-after` header, so honour it instead of your own backoff when present.
  The official SDKs already retry (2 retries by default), so a wrapper like this mainly adds the timeout policy and
  the fallback model. Count both layers when you set attempt limits.
- **Prompt caching (SIMULATION).** On the Anthropic API:
  - the prompt renders tools → system → messages, and a cache hit needs an exact prefix up to a `cache_control`
    breakpoint (up to 4)
  - writes cost 1.25x (5-minute TTL) or 2x (1-hour TTL); reads cost about 0.1x, or less on the newest models
    (0.05x on Opus 5.5 and Sonnet 5.5)
  - the minimum cacheable length is model dependent (512-4096 tokens); shorter prefixes silently don't cache
  - check `usage.cache_read_input_tokens` to know it works
  - the mock estimates tokens at 4 characters each, and caches the system prompt plus tool names only
- **Batch.** Real Message Batches: 50% of normal prices, up to 100,000 requests or 256 MB per batch, most finish
  within an hour, the limit is 24 hours, results are kept 29 days, and results come in any order. Result types are
  `succeeded`, `errored`, `canceled` and `expired`. A real batch request *may* define tools, but if the model asks
  for one, the result simply ends in `tool_use`; continuing needs another request. This mock refuses tools
  outright to make the point.
- **Triage** decides LOW/HIGH with a visible rule (amount > 5,000 or under investigation). A real cheap model would
  decide from the text, and you would measure its routing accuracy with P09 before trusting it.
- **Prices** are the mock's (`CostCalculator`): haiku 0.10/0.50, sonnet 2/10, opus 4/20 per million tokens,
  shaped like the current Claude price list.

## What production would add

- Micrometer Tracing with an OpenTelemetry exporter to a real backend (Tempo, Jaeger, a vendor). Trace sampling
  and trace ids in the logs.
- Metrics to Prometheus or similar, with dashboards and alerts on error rate, p95 latency, cost per hour and budget stops.
- Budgets at several levels (per claim, per customer, per day). Cost reconciled against the provider's usage
  reports, not just your own estimate.
- A circuit breaker (Resilience4j) so a dead model is skipped after a few failures, instead of every call re-trying
  it (stage 3c paid 12 failed attempts). Also bulkheads and rate limiting on your side.
- `retry-after` handling, an overall deadline per user request, and idempotency for any tool call that is retried.
- Real prompt-cache settings on the provider, verified with the usage fields in a standing test.
- A job scheduler for batches: polling with backoff, storing batch ids, alerts on `expired`, results written to the
  database by `custom_id`.
- Routing decisions checked by evals, plus a canary when you change tiers.
- PII-safe telemetry: prompts and completions kept out of spans by default (Spring AI's observation content logging
  is opt-in for this reason).

## Self-check questions

1. **Why does a subagent on a virtual thread need `.parentObservation(run)`?**
   The current observation is a thread-local. A new thread has none, so without it the subagent's observations
   start a new trace and lose the claim.
2. **Why is the claim id a high-cardinality key value on the trace, but not a metric tag?**
   A trace stores each run separately, so many distinct ids are fine. A metric creates one time series per tag
   value, so millions of claims would mean millions of series.
3. **What does the budget guard compare, and why before the call?**
   It compares spent so far plus the worst case of the next call (input estimate plus `max_tokens` output) with
   the limit. After the call the money is already spent.
4. **Which failures does `ResilientChatModel` retry, and what happens when attempts run out?**
   429, 529 and timeouts, with exponential backoff and jitter, up to `maxAttempts`. Then the fallback model gets
   its own attempts. Anything else fails at once.
5. **Why does resubmitting a batch send only 4 requests in stage 4?**
   Successes are kept by `custom_id`. Only DOC-5004 (overloaded), DOC-5007 (expired) and DOC-9001 go again, and
   DOC-9001 is split into two parts because the same request would fail again.

## Interview questions

1. **"How would you find out why one claim cost five times the average?"**
   Look up its trace by claim id. The per-agent and per-model-call cost (tokens times price) shows which agent and
   which round trip it was: a long tool loop, a big document, the expensive model chosen by mistake. Then check
   whether a budget guard should have stopped it. Keep per-claim cost in a ledger or the trace, not in metric tags.
2. **"The model API starts returning 529s at peak. What does your client do?"**
   Retry with exponential backoff and jitter, honouring `retry-after`, with a small attempt limit and a timeout per
   attempt. Then fall back to another model or provider. Add a circuit breaker so you stop hammering a dead
   endpoint. Make every failed attempt visible in metrics and traces. Never retry 4xx validation errors.
3. **"How do you cut LLM cost without hurting quality?"**
   - Free wins first: put stable content first and cache it, size `max_tokens` to the task, batch work nobody
     waits for (about half price).
   - Then tiering: a cheap model for triage and lookups, the strong model only where evals show it matters.
   - Measure each change with evals and cost per completed task, not cost per request.
