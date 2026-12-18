# API walkthrough

Start the local stack using README. `scripts/demo.py` is the executable end-to-end example; it reads the generated `.env` without printing tokens. Examples below assume shell variables `ANALYST_TOKEN` and `REVIEWER_TOKEN` hold appropriate bearer tokens from your identity provider or development file. Do not copy real tokens into logs, source or tickets.

## Investigation and exact approval

```bash
curl -sS -X POST http://localhost:8081/api/payments/P123/investigations \
  -H "Authorization: Bearer $ANALYST_TOKEN" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: payment-case-001' \
  -d '{"question":"Investigate the duplicate payment P123"}'
```

HTTP 202 returns `{"runId":"<actual-id>"}` and Location. Poll `GET /api/runs/<actual-id>`. The response is a database projection; `result`, `proposal`, `approval` and `request_payload` are JSON strings when present. Parse the proposal string to obtain its hash. A production public API would normally project narrower versioned DTOs rather than expose this diagnostic record.

```bash
curl -sS http://localhost:8081/api/runs/ACTUAL_RUN_ID \
  -H "Authorization: Bearer $ANALYST_TOKEN"
curl -sS -X POST http://localhost:8081/api/runs/ACTUAL_RUN_ID/approval \
  -H "Authorization: Bearer $REVIEWER_TOKEN" -H 'Content-Type: application/json' \
  -d '{"proposalHash":"ACTUAL_PROPOSAL_HASH","decision":"ACCEPT","reason":"Verified duplicate, amount and account evidence"}'
```

The reviewer must have approve scope and a different subject from the requester. A stale hash returns 409. ACCEPT authorizes only this proposal; the executor rechecks current payment version, amount, currency and policy. NEEDS_REVISION or OVERRIDE records a human disposition and does not execute a refund. The reference API does not turn an arbitrary override into an alternative payment instruction.

Retry a lost submission response with the same key, body and identity context. Reusing the key for a changed request returns 409. Use a new key for a deliberately new investigation. Cancellation is asynchronous: `POST /api/runs/<id>/cancel` returns 202; poll to observe the final outcome and reconcile any in-flight action.

## Pattern selection

POST `/api/payment-requests` with Idempotency-Key and one of these bodies:

| Request | Behavior |
|---|---|
| `{"type":"STATUS","paymentId":"P124"}` | HTTP 200 authoritative status; zero model calls |
| `{"type":"POLICY","question":"duplicate payment refund"}` | HTTP 202 scoped retrieval and one model call; zero tools |
| `{"type":"INVESTIGATE","paymentId":"P124","question":"Why is it pending?"}` | HTTP 202 durable bounded agent loop |

Direct bounded retrieval endpoint: POST `/api/answers` with `{"question":"refund policy","scope":"investigate","version":"v1"}`. No approved retrieval results means a controlled rejection, not an answer from unsupported model memory.

## Supplier review

```bash
curl -sS -X POST http://localhost:8082/api/reviews \
  -H "Authorization: Bearer $REVIEWER_TOKEN" \
  -H 'Content-Type: application/json' -H 'Idempotency-Key: supplier-case-001' \
  -d '{"supplierId":"supplier-1","units":[{"id":"liability","version":"v1","specialist":"commercial","text":"The supplier requests unlimited liability."},{"id":"privacy","version":"v1","specialist":"privacy","text":"Personal data must be deleted after termination."},{"id":"sla","version":"v1","specialist":"operations","text":"Service level: uptime 99.9 percent."}]}'
```

For extraction, POST raw bytes to `/api/reviews/document?supplierId=supplier-1` with Content-Type `text/plain` or `application/pdf` and Idempotency-Key. Text headings beginning `## ` create section boundaries; long sections are chunked. PDF pages without extractable text are rejected with an OCR-required error. Only commercial/privacy/operations specialist names are allowed. Maximum 50 units; duplicate IDs or missing versions fail before launch.

## Conversations, knowledge and feedback

| Endpoint | Body / parameters | Permission and contract |
|---|---|---|
| POST `/api/sessions/session-1/turns` | `{"runId":"completed-payment-id","expectedVersion":0,"question":"original exact question"}` | investigate; commit validated user+assistant turns atomically; returns new version (2 for first pair) |
| GET `/api/sessions/session-1` | None | investigate; tenant-scoped transcript |
| POST payment investigation | Add `"sessionId":"session-1"` | Loads prior committed turns; current question stays last |
| POST `/api/knowledge` | `{"id":"refund-policy","version":"v2","scope":"investigate","text":"Approved policy text"}` | operate; immutable version ingestion |
| GET `/api/knowledge` | `scope=investigate&version=v2&query=refund` | Caller must hold the requested scope |
| GET `/api/runs/<id>/budget` | None | Business-role, tenant-scoped run budget; child reads resolve parent budget |
| GET `/api/runs/<id>/audit` | None | review; chain validity and events |
| POST `/api/runs/<id>/feedback` | `{"classification":"ACCEPT","reason":"Verified downstream","downstreamSuccess":true}` | review; optional editedOutput, classifications ACCEPT/NEEDS_REVISION/OVERRIDE |
| POST `/api/runs/<id>/retry-delivery` | None | operate; redrive DEAD commands after diagnosis |

The MCP server is at `/mcp`, requires policy.read and speaks MCP Streamable HTTP. Use the SDK adapter/test, not a guessed REST JSON body. It exposes only `lookupPolicy`, with an allowed specialist. These are generic reference policies, not a tenant-specific policy database.

## Error semantics

401: missing/invalid bearer token. 403: inaccessible tenant/resource or missing permission. 400: malformed business input. 409: stale state, changed idempotency payload or approval conflict. 429: request/admission budget exhausted. 500: unexpected server failure with a generic public error. Asynchronous failures appear in the run's terminal result; HTTP 202 is acceptance, not business completion.
