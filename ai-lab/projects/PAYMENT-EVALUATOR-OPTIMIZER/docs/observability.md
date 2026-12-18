# Observability and decision audit

`execution_events` records staged decisions, not just final response text:

- REQUEST, FACT_FETCH, GENERATOR, VALIDATOR, JUDGE, QUALITY_GATE, OPTIMIZER
- attempt number, outcome, JSON event payload and timestamp
- The execution record contains the final `state` and `answer` (if approved)
- Review records store the human's actual decision and correction
- Feedback records capture separate business outcome signals

Micrometer metrics currently include `payment_ai_execution_total{outcome}` and `payment_ai_execution_duration`. Actuator exposes health/metrics. The Spring AI chat-client/model layers support additional observations when configured.

## Upgrade for production tracing

- Propagate an OpenTelemetry trace/span ID across HTTP, business API calls, LLM generator, judge and optimizer stages.
- Use low-cardinality tags for model role, workflow stage and outcome.
- Keep detailed prompts and evidence encrypted with access controls instead of sending them to metrics backends.
- Record model identifiers, prompt versions, token usage, cache status and provider latency in attempt metadata.
- Add alerts for judge outages, increasing review rate, unsupported-claim overrides and stuck pending cases.

**Reconstruction** means fetching the original archived inputs and outputs and decision trail. It does not guarantee rerunning a stochastic model produces identical text.
