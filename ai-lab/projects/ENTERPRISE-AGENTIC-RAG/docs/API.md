# API guide

All endpoints except static UI assets and health require authentication. Mutations require `X-Copilot-Request: 1`, Content-Length and a maximum 14 MB body; chunked uploads are not supported. Live tokens need issuer/audience validation, tenant, subject and allowed roles. Use TLS outside the loopback demo.

| API | Purpose / authority |
|---|---|
| `POST /runs` | ANALYST submits typed task with `Idempotency-Key` |
| `GET /runs/{id}` | Owner state/budget/reason and only released answer |
| `POST /runs/{id}/cancel` | Owner cancellation; fences late workers |
| `GET /runs/{id}/events` | Finite SSE progress snapshot; no raw sources/drafts |
| `POST /runs/{id}/clarification` | AWAITING_INPUT, expected revision, same objective/service, at most two amendments |
| `GET /runs/{id}/plans`, `/candidates`, `/assessments`, `/trajectory` | Protected reviewer/admin diagnostics; tenant and source access checked |
| `GET /reviews/{id}` | Exact draft, evidence, judgment and approval binding |
| `POST /reviews/{id}/decisions` | APPROVE, EDIT, REJECT, REQUEST_EVIDENCE with expectedRevision, binding and reason |
| `POST /ingestions` | Source bytes/version/readers; INGEST and APPROVER for activation |
| `GET /ingestions/{id}`, `POST /ingestions/{id}/retry` | Status and explicit ingestion retry |
| `POST /search` | Authorized evidence search, no generation |
| `GET /citations/{id}` | Resolve protected source evidence with current authorization |
| `POST /feedback` | Feedback enters PENDING_REVIEW |
| `POST /admin/principals` | Register subject in authenticated tenant |
| `PUT /admin/documents/{id}/acl` | Replace registered readers, invalidate stale evidence |
| `DELETE /admin/versions/{id}` | Withdraw version |
| `POST /admin/evaluations/retrieval`, `/corpus` | Admin-only own-scope ranked diagnostics / bounded complete eligible corpus |
| `GET /runs/{id}/evaluation` | Protected trajectory invariant report |
| `GET /actuator/health`, `/actuator/prometheus` | Public health; ADMIN metrics |

```bash
curl -u analyst:local-demo-only http://127.0.0.1:8080/runs \
  -H 'Content-Type: application/json' -H 'X-Copilot-Request: 1' \
  -H 'Idempotency-Key: ach-restart-example-1' \
  --data '{"type":"PROCEDURE_QA","question":"What approval, restrictions and prerequisites apply to ACH-INTAKE restart?","serviceId":"ACH-INTAKE","documentId":null,"versions":[]}'
```

Task types: PROCEDURE_QA, VERSION_COMPARISON, OPERATIONAL_BRIEF. Comparisons require the logical source ID as documentId and two distinct version labels. Q&A is a bounded procedural-control template, not a general open-domain chatbot.

Ingestion fields: sourceId, immutable version, title, serviceId, safe fileName, contentBase64, registered readers, epoch-millisecond effectiveAt, approved. Tenant comes from authentication. Future sources cannot activate early.

Review decisions bind to the exact current revision and content. EDIT supplies an editedDraft and always requires fresh checks and a new approval. Approval cannot transfer to edited content.

HTTP 202 means accepted, not finished. Handle 409 as stale/conflicting state, 429 as capacity pressure, 403 as authority denial, and 404 for inaccessible resources. Terminal abstention can be a safe business outcome even when the HTTP transport succeeded. Errors expose stable codes, not stack traces.
