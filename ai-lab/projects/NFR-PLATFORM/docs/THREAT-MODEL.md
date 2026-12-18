# Threat model

Scope: authenticated users, untrusted uploaded documents, model output, network dependencies, service identities, operators and stored execution history. The reference system is a tenant-collaboration model, not a complete case-assignment or regulatory access-control system.

| Threat / boundary | Implemented control | Residual risk and production acceptance |
|---|---|---|
| User forges tenant or reviewer | Signed JWT, issuer/audience/time validation, tenant claim, required scopes | Validate real OIDC discovery, signing-key rotation and disabled-user behavior. Case ownership and organization hierarchy require additional authorization. |
| Policy service accesses business records | Business-role check on run and budget reads; policy.read only on MCP | Review all newly introduced endpoints against a role matrix. Service and user audiences should be separated at the identity provider. |
| Document tells agent to refund or call arbitrary URLs | Domain tool allowlist; no mutation tool in model catalog; fixed MCP host; trusted RunInput resource | Model may produce misleading prose despite valid citations. Add adversarial corpus, semantic grading and human review. |
| Model injects tenant/resource in arguments | ToolContext supplies identity and bound resource from workflow input | External adapters must enforce the same binding and validate all arguments. Never expose generic SQL, shell or unrestricted HTTP tools. |
| Prompt injection changes approval | Approval comes from signed HTTP identity, exact proposal hash and independent reviewer | Reviewer may be socially engineered. Show authoritative evidence, amount, currency and resource version in the real approval UI. |
| Duplicate or ambiguous refund | Operation key, request hash, current version, atomic local mutation | Remote payment system must support idempotency and status reconciliation. Cancellation does not undo a committed refund. |
| Cross-tenant RAG/cache leak | Tenant, scope and version filtering before ranking; same dimensions in cache key | Database backups, logs, traces and model-provider retention need separate access policies. No database row-level security is configured. |
| Forged coverage or stale worker output | Exact unit IDs, versions, statuses and source citations | Source extraction may omit meaning. OCR, table extraction and language-specific evaluation are not implemented. |
| Model/provider stalls or returns huge data | Bounded executor/queue, deadlines, turn/tool/token/cost limits, output bounds | Cancellation of a Java future may not stop a remote billable call. Provider-side quotas and network timeouts are also needed. |
| Document/parser resource exhaustion | 1 MiB HTTP limit, page/unit limits, explicit scanned-page rejection | Compressed PDFs may expand greatly; run hostile ingestion in a memory/CPU-isolated service and malware-scan uploads. The in-process parser is a baseline. |
| Audit editing | Transactional append, chained hashes, sequence/head verification, runtime-role grant example | An administrator who rewrites the chain and head can defeat this. Export signed checkpoints to separate immutable storage for stronger assurance. |
| Secrets or customer content leak | No credentials in tool arguments; OAuth cache; generic public errors; no prompt metric labels | Prompts/tool results are in SQL/Temporal evidence. Encrypt, minimize, restrict and expire them. Log/audit review is required before real data. |
| Dependency supply-chain compromise | Pinned versions, Maven wrapper, Dependabot and CI | Add SBOM, image/dependency scanning, provenance signing and approved registries. Scanning is not executed or certified by this artifact. |

## Fail-closed and fail-open decisions

Authorization, budget reservation, required audit writes, proposal revalidation and coverage gates fail closed. Optional trace export must not block business execution. A transient read-tool dependency failure can be returned as a structured error to the model after bounded retries; the agent still cannot cite missing evidence or execute a mutation without the separate gate.

## Data classification and deletion

JWT secrets, provider keys and OAuth client secrets are secret-manager material. Requests, source text, model outputs, reviewer notes and workflow histories may contain confidential personal/business data. Treat derived summaries as the same classification as their sources. Encryption at rest and network TLS are deployment responsibilities; the local stack is for synthetic data.

Deleting an application row is not a complete erasure: include Temporal histories, backups, observability exports, caches and provider-side retention. Define legal-hold handling, approved retention intervals and an auditable deletion process before ingesting sensitive production material. No automatic customer-data deletion policy is enabled by this project.

## Security release exercises

Run cross-tenant read/write attempts; service-token misuse; scope removal; replayed/stale approvals; hostile instructions in each document section; fabricated source IDs; MCP host failure; oversized/decompression-heavy files in isolation; revoked keys; and a compromised runtime database account attempting audit modification. Store expected results and independent reviewer sign-off. Existing tests cover a subset, explicitly listed in VALIDATION.
