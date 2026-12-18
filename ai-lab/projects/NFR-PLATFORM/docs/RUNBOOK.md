# Operations and recovery runbook

Use a restricted operator identity, record the incident ID and preserve evidence before redrive. Run queries on the affected application's database. All examples are diagnostic; do not run bulk mutations against production without a reviewed recovery procedure.

## Initial triage

1. Identify tenant, run ID, task queue, time window and trace ID. Do not put raw prompts or personal data in incident titles.
2. Read run status, budget, audit chain and pending proposal through the authorized APIs. Inspect Temporal execution/history for the same workflow ID.
3. Separate API acceptance failure, queued delivery, Activity dependency failure, human waiting, policy rejection and poor answer quality. They have different owners and recovery paths.
4. Check outbox backlog/dead gauges, Activity queue delay, model failures, database pool pressure and provider status. HTTP 202 is not success of the business action.

Useful read-only queries (bind run ID/tenant as parameters in your operational client):

```sql
select id, tenant, status, domain, updated_at from runs where tenant = ? and id = ?;
select kind, state, attempts, available_at, lease_until, last_error from outbox where run_id = ?;
select * from run_budget where run_id = ?;
select operation_key, resource_id, result from business_actions where tenant = ?;
select status, count(*) from runs group by status;
```

Model reservations are evidence of attempted/possibly billable work. Do not clear them to make a run fit its budget. Unknown provider outcomes must remain conservatively charged until reconciled by an approved accounting process.

## Failure playbooks

| Symptom | Diagnose | Safe recovery |
|---|---|---|
| QUEUED and no Temporal workflow | Outbox NEW/LEASED/DEAD, Temporal endpoint/TLS/namespace, worker queue | Restore connectivity; leases expire and retry automatically. If DEAD, inspect then POST retry-delivery. Preserve workflow ID. |
| START delivered twice | Lost acknowledgement, expired dispatcher lease | Expected replay; duplicate workflow ID is rejected. Fenced lease token prevents a stale owner overwriting a newer delivery result. |
| Model timeout / circuit open | Provider latency, local executor saturation, queue age, token reservation | Let bounded retries operate. Reduce admission or fix dependency. Do not add nested unbounded SDK retries. |
| WAITING_FOR_APPROVAL | Proposal, reviewer availability, timer, approval outbox | Authorized reviewer accepts exact hash or records revision/override. Expired runs need a new request; never edit status to bypass the timer. |
| Accepted approval but no action yet | Approval command, worker/Activity status | Restore worker/delivery; never submit a second refund with a new operation key merely because an acknowledgement is absent. |
| Ambiguous financial effect | Operation record and real downstream status | Reconcile by original operation key; retry only under downstream idempotency contract. Human escalation if status cannot be established. |
| INCOMPLETE supplier review | Exact missing/failed/stale unit IDs and original manifest | Correct extraction/dependency/input and create a new review with versioned units. Do not accept synthesis that omits units. |
| Projection RUNNING after Temporal closure | Compare terminal Temporal status and SQL audit | Reconciler repairs failed/cancelled/timed-out executions. It does not invent successful results when state is unavailable. Escalate conflicting success evidence. |
| 429 admissions | Fixed-window rate and tenant active count | Back off; inspect long human waits/DEAD starts. Do not raise every limit without downstream capacity evidence. |
| Audit chain mismatch | Sequence/head/hash and restricted-access history | Freeze affected action processing, preserve copies and investigate. Never “repair” a hash chain by recomputing history without evidence governance. |

Redrive is an operations action after the root cause is corrected. It resets DEAD delivery attempts; it does not reset a business result or give a new operation identity. The request is audited. The current operator endpoint covers all DEAD commands for that run, so inspect every command before invoking it.

## Failure drills before production

| Drill | Required assertion |
|---|---|
| Kill worker after model Activity completes | Replay uses recorded result; inspect provider calls and audit for unintended repeats |
| Lose model response before local persistence | Retry bounded; unknown attempt stays charged; spend ceiling respected |
| Kill dispatcher after remote start | Same workflow ID exists once; outbox eventually SENT |
| Hold/expire outbox lease, run another dispatcher | Older lease cannot clobber current state |
| Cancel during approval wait | No newly authorized refund; terminal state and tenant capacity reconciled |
| Change payment after proposal | Old approval cannot execute against changed version |
| Stop DB during action transaction | Local ledger/action/audit commit together or roll back |
| Partition MCP or provider | Bounded failures, no unauthorized fallback, clear incomplete/failed outcome |
| Return 48 of 50 units or duplicate two | Coverage blocks acceptance even when raw result count is 50 |
| Restore backups into isolated environment | Reconcile application, Temporal and downstream operation records before enabling writes |

The repository automates selected unit/integration versions of these exercises; infrastructure chaos and restore drills are not claimed as executed. See VALIDATION.

## Backup, disaster recovery and retention

Back up PostgreSQL and the production Temporal persistence system using their supported mechanisms. Record checkpoint times and tested restore duration. Restore to an isolated environment with outbound mutation disabled, verify audit heads, compare in-flight workflows and downstream operation keys, then decide which workers can resume. Independent snapshots are not automatically transactionally consistent across systems.

Candidate RTO 30 minutes / RPO 5 minutes are design hypotheses, not measured guarantees. Test them with realistic data sizes and the actual providers. Define who can authorize resumption after ambiguous payment effects.

Set retention for run payloads, model responses, conversations, outcomes, knowledge versions, Temporal history, backups and traces. Legal holds override ordinary expiry. Keep action idempotency records for at least the full downstream retry/reconciliation window; deleting them too early reopens duplicate-effect risk. The project cleans expired admission-rate buckets, not confidential business evidence. Implement business retention with owner-approved jobs and deletion audit.

## Release rollback

Stop new admissions or route canary traffic back before changing workers. Check schema/history compatibility. Restore the previous compatible application image and keep workers needed by older histories. Do not roll back authoritative business transactions to simulate a software rollback. Use a separate authorized compensating operation where the business supports one.
