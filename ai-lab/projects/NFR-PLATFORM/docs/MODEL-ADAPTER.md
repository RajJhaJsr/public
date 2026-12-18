# Model adapter and prompt contract

`OneTurnModel` is the seam. `FixtureModel` supplies deterministic responses for repeatable control-flow tests. `SpringAiModel` uses the Spring AI `ChatModel` API and native tool-call messages. The `live` or `production` profile selects the live adapter. The workflow, rather than the adapter, executes tools and decides when to call the model again.

## One invocation

1. `ModelGateway` checks for an already persisted result for the exact step/input hash.
2. Reserve one model attempt and its conservative input/output cost ceiling in SQL.
3. Build a bounded, correctly paired context window. Preserve whole assistant/tool-response groups.
4. Invoke the provider through a bounded executor and circuit breaker; provider retries are disabled in favor of the Activity policy.
5. Validate response size and tool-count limits, settle known usage, save the response and append model audit metadata.
6. Return to the workflow, which validates structured output or invokes allowlisted tools in Activities.

If the provider succeeded but the local result was not saved, a retry can incur another charge. Reservations remain conservative for unknown outcomes. No generic API client can guarantee exactly-once billing across that gap.

## Structured output and evidence

The normal schema is `Answer(summary, evidenceIds, recommendation)`. Allowed recommendations are REFUND, OPEN_TRACE, REVIEW, ESCALATE and NONE. A recommendation is not execution authority. The judge schema is `Grade(passed, score, defects)`. `BeanOutputConverter` supplies schema instructions and typed parsing; code validates evidence membership and allowed values. Invalid JSON is a failed Activity/output, not silently accepted text.

The system prompt identifies evidence as untrusted content and tells the model to use authorized sources. This prompt is defense in depth. Tool binding, scope checks and proposal authorization remain Java controls outside model discretion.

Prompt version identifiers (`payment-v1`, `worker-v1`, `report-v1`, `answer-v1` and judge versions in code) travel with inputs and audit. There is no external prompt registry or dynamic configuration service in this baseline. Change prompt content and its version together; record source commit, model identifier and dataset version for evaluations.

## Provider constraints

The durable `Turn` contract stores text, tool calls and tool responses. It does **not** round-trip opaque reasoning blocks, thought signatures, encrypted state or provider-specific continuation tokens. Use a model whose multi-turn native tool protocol works with this contract, or extend the durable schema and adapter with compatibility tests before enabling such features. Do not assume every reasoning model works because Spring AI can create a client for it.

The supplied integrations are OpenAI and Ollama. No Claude client or Claude Agent SDK is required. Adding Anthropic would require its Spring AI dependency/configuration and the same contract tests; it is not configured in this artifact. Provider selection is an operator configuration, not an automatic fallback. Unreviewed fallback can change data residency, quality, tool behavior and cost.

## Choosing a model

Use deterministic code for status lookup and policy enforcement. Evaluate a smaller model for bounded evidence answers and classification; evaluate a stronger model for difficult synthesis and ambiguous contract reasoning. Keep the same frozen cases, compare per-segment quality, abstention, p95 latency, tokens, spend and accepted business outcomes. Promote only when every required segment meets its gate. The repository does not claim measured superiority for any named model or contain current price recommendations.

Live runs require operator-provided credentials and may incur costs. No live-provider calls were needed for the included fixture test suite. The default `5` micro-USD/token reservation rate is illustrative planning configuration, not a provider price quote; set conservative input/output rates or extend accounting to your actual model billing scheme.
