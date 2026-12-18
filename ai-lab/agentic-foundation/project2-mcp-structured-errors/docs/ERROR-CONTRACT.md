# Structured error contract

MCP defines `isError` at the CallToolResult level. Our application defines `errorCategory`, `isRetryable`, `code`, and `message` inside `structuredContent`. These are application fields, not mandatory MCP fields. The text fallback is JSON containing the same payload plus the top-level flag.

Illustrative JSON-RPC result (without outer JSON-RPC wrapper):

```json
{
  "isError": true,
  "structuredContent": {
    "data": [],
    "error": {"errorCategory":"BUSINESS","isRetryable":false,"code":"POLICY_RESTRICTED","message":"Payment status is restricted by policy; contact support."}
  },
  "content": [{"type":"text","text":"{\"isError\":true,\"data\":[],\"error\":{\"errorCategory\":\"BUSINESS\",\"isRetryable\":false,\"code\":\"POLICY_RESTRICTED\",\"message\":\"Payment status is restricted by policy; contact support.\"}}"}]
}
```

The normalized tool response shown to the model adds `attempts` and `retryExhausted` for local retry observability. Valid empty results have `isError=false` and `data=[]`, without `error`. Invalid envelopes become a non-retryable PROTOCOL error. Transport/SDK exceptions become a conservative ACCESS failure (not retried unless explicitly classified in production); the synthetic timeout here is a downstream business-service timeout conveyed as a valid MCP result, not a simulated network timeout.

| Payment ID | Result | Max attempts=3 |
|---|---|---|
| PAY-100 | Success / SETTLED / INR 7300.00 | 1 |
| PAY-EMPTY | Valid empty success | 1 |
| PAY-FLAKY | First call per requestId transient error, second success | 2 |
| PAY-DOWN | Always transient | 3, exhausted |
| invalid | Validation error | 1 |
| PAY-BLOCKED | Business error | 1 |
| PAY-PRIVATE | Permission error | 1 |

Only known transient errors and idempotent reads are retried. A stable requestId correlates attempts. Delay 100 ms then 200 ms; no sleep after final attempt. Never automatically retry payment creation/refunds without server-side idempotency. Do not trust retry metadata from arbitrary untrusted servers; validate category and enforce independent budgets.
