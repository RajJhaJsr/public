# Failure handling, retries and recovery

| Problem | Policy |
|---|---|
| Invalid status/settlement in draft | Optimize once within bounded revision budget |
| Missing authorized evidence | One bounded additional facts fetch |
| Evidence identifier not authorized | Uncorrectable hard failure -> human review |
| Conflicting backend facts | Preserve conflict -> human review |
| Judge throws | Fail closed to human review, don't assume PASS |
| Persistent bad draft | Stop at revision limit |
| Customer accesses someone else's payment | Deny before LLM invocation |
| Duplicate request | Principal-scoped idempotency key returns existing execution |
| App restart during read-only generation | Requeue `RUNNING` execution on single-instance startup |
| Reviewer retries approval | DB conditional write prevents double decision |

## Production deficiencies to address before deployment

- Demo scheduler supports a **single JVM only**. Multiple replicas need leases, visibility timeouts, or durable workflow infrastructure.
- Model transport/read timeouts and retry/circuit-breaker configuration must be introduced at the network client level; an orchestration deadline alone does not interrupt a blocked call.
- Event and state persistence should be atomic where required (outbox, transaction boundaries).
- Source refresh mid-run must use version checks or re-evaluate the whole response.
- Implement exponential backoff only for transient *idempotent* operations; do not blindly repeat payment mutations.
- Add load testing, soak testing, resource limits and queue backpressure.
