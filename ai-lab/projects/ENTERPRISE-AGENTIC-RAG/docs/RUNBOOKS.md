# Operating runbooks

| Situation | Required action |
|---|---|
| Failed/expired run | Inspect terminal reason, last event, budget ledger and model-attempt status. Keep UNKNOWN_USAGE reservations. Never reset budgets or replace a failed judge with PASS. |
| Dead worker/stale lease | Allow fenced takeover; confirm stale owner cannot checkpoint/release. Read-only inference may execute again; physical DMR cancellation is not guaranteed. |
| Ingestion quarantine | Inspect reason. Remediate oversized clauses, uncertain tables, unsupported images or corrupt archives. Changed bytes need a new immutable version and approval. Do not silently downgrade extraction. |
| Transient ingestion fault | Explicit retry of the canonical job; completed parsed/index stages can be reused. Keep the prior active version available until activation succeeds. |
| SOURCE_OR_ACCESS_CHANGED | Start work under current authorization/evidence. Old judgments and approvals cannot transfer. Tenant-wide epochs deliberately invalidate unrelated older runs too. |
| Model/parser outage | Inspect endpoint health, capacity, context limits, tokenizer and JSON contracts. Restore approved artifacts/configuration. No unapproved hosted fallback. |
| Semantic regression | Compare retrieval-only and oracle-generation results; isolate missing evidence from unsupported generation. Freeze evaluation manifests and inspect traces before changing prompts/models. |
| Review backlog | Monitor wait age and admission occupancy. Route only to authorized reviewers. Never auto-approve; review/total-age deadlines expire work. |
| Suspected leakage | Disable affected access, preserve protected evidence, investigate source/ACL/model boundaries and follow the organization's incident process. |

## Backup and restore

The HTTP suite demonstrates a real Java hard-kill and **offline H2 file copy/restore**. It uses a temporary database. The demo sets WRITE_DELAY=0 after a test exposed checkpoint loss with delayed writes. Stop a normal demo before copying its database files.

Live PostgreSQL requires encrypted physical backups/WAL archiving and PITR under platform policy. Retain roles, extension versions, source bytes, model/prompt/configuration manifests and encryption-key recovery procedures. Define business RPO/RTO; none is measured for production here.

Restore into an isolated instance. Verify extension/schema compatibility, non-owner RLS, source/version hashes, pending leases/reviews and release/outbox counts. Never point restored test workers at production integrations. Rehearse failover, backup corruption and interrupted indexing before go-live.

## Rollout and rollback

Build immutable images; resolve/hash-lock dependencies; produce an SBOM; scan software and model artifacts/licenses. Run deterministic, real-extension, real-model, expert-quality and adversarial suites. Prefer additive compatible migrations. Keep migration credentials outside normal runtime pods and automatic release disabled until calibration is approved. Roll back prompt/model/tokenizer/index contracts together when necessary.

## Retention and audit

Inputs, sources, outputs and reviewer comments are protected artifacts and may contain confidential information. Configure encryption, retention, legal holds, artifact-access audit and immutable export. The repository does not implement a retention worker, legal-hold workflow, outbound outbox dispatcher or production backup service. Those are explicit deployment integrations rather than implied guarantees.
