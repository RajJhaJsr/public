# Deployment and release guide

## Local development

Use Java 17+, the pinned Maven wrapper, Docker Compose and Python 3. Run README commands in order. `dev-env.py` creates random local credentials in a private `.env`, which is excluded from source. The Dockerfile runs the selected executable JAR as UID 10001. Compose uses separate payments/reviews databases and a local Temporal development service. H2 remains the default for non-Compose local Java runs and portable tests.

**Compose is a synthetic-data development stack.** Its PostgreSQL user is an owner, Temporal start-dev is not an HA deployment, service traffic is plaintext inside the Compose network, and static development JWTs expire after an hour. Optional telemetry: `NFR_OTLP_ENABLED=true docker compose --profile observability up --build -d`. Merely enabling the profile does not toggle application export.

## Production configuration contract

| Setting | Purpose |
|---|---|
| `SPRING_PROFILES_ACTIVE=production` | Live model, OIDC, no fixtures, PostgreSQL; startup guard rejects weaker core settings |
| Review `SPRING_PROFILES_ACTIVE=production,mcp` | Enables real policy MCP transport instead of local policy retrieval |
| `NFR_AUTH_ISSUER`, `NFR_AUTH_AUDIENCE` | Approved OIDC issuer and API audience; tokens need tenant, subject and scope claims |
| `NFR_JDBC_URL`, `NFR_DB_USER`, `NFR_DB_PASSWORD` | Separate runtime database and least-privilege credentials for each app; use TLS/hostname verification in JDBC URL |
| `TEMPORAL_ADDRESS`, `TEMPORAL_NAMESPACE` | Production Temporal endpoint and namespace |
| `NFR_TEMPORAL_TLS=true` | Required by ProductionGuard |
| `NFR_TEMPORAL_CA`, `NFR_TEMPORAL_CERT`, `NFR_TEMPORAL_KEY` | Mounted PEM trust/client material; mTLS when client cert/key supplied |
| `NFR_PROVIDER`, `NFR_MODEL`, `OPENAI_API_KEY` | Approved model configuration; provider choice is not automatic fallback |
| `NFR_MCP_URL` | Fixed HTTPS policy-service origin, with network egress allowlist |
| `NFR_SERVICE_TOKEN_URL`, `NFR_SERVICE_CLIENT_ID`, `NFR_SERVICE_CLIENT_SECRET` | OAuth client credentials; cached token refreshed before expiry |
| `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENABLED=true` and endpoint | Approved telemetry collector; production sampling defaults to 0.1 |

Do not enable fixture mode in production to make deployment easier. Production profile does not replace the simulated PaymentLedger with a real payment adapter: that integration is an explicit release requirement. The policy service imports security directly and does not use the core ProductionGuard; configure its OIDC mode/issuer/audience and HTTPS ingress explicitly.

## Database migration and privileges

Production disables automatic Flyway on app startup. Run migrations once per app database under a separate migration identity before rollout. Build the executable payment JAR, then use Boot's PropertiesLauncher to invoke the supplied migration main:

```bash
# Supply NFR_MIGRATION_JDBC_URL / USER / PASSWORD via the deployment secret mechanism.
java -Dloader.main=com.example.nfr.core.DatabaseMigration \
  -cp payment-app/target/payment-app-1.0.0-exec.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher
```

This uses the same `db/migration` resources as the app. Repeat against the reviews database. Review `infra/postgres/runtime-role.sql` as a grant template; change its role/database/schema names for your environment and verify the runtime account cannot update/delete audit records. The example does not configure database row-level security. Backup and restore ownership belongs to the database operator.

## Kubernetes scaffold

`infra/kubernetes/payments.yaml` is a deployment example with two replicas, non-root execution, resource limits, probes, PDB, HPA and a mounted Temporal TLS secret. `default-deny.yaml` intentionally denies traffic until the operator supplies namespace-specific allow policies. These are scaffolds, not a one-command production deployment. Create equivalent review and policy deployments with their correct ports/profiles, independent config secrets and network policies.

Required environment work: registry image digests, secret-manager injection, TLS ingress, DNS/issuer/JWKS egress, PostgreSQL/Temporal/model/MCP egress, collector egress, Prometheus scrape authentication, topology and autoscaling metrics. Permit only dependencies actually used. The current readiness probe shows application readiness; it is not a comprehensive model/provider/Temporal health certification. Avoid using provider health as liveness, which can trigger restart storms during an external outage.

Capacity planning must include all replicas: 4 model slots per process becomes 16 at four replicas, while a provider quota may remain global. CPU HPA is illustrative; queue age and model saturation are stronger workload signals. Tenant limits are shared by database, but model concurrency/rate controls are process-local. Add a distributed provider quota governor if account-wide limits require it.

## Rollout and rollback

1. Freeze prompt, policy, schema and model versions with release evidence.
2. Run default tests and PostgreSQL checks, dependency/image scans and real-model segment evaluation.
3. Back up and test compatibility of schema migrations. Apply expand-only changes first.
4. Replay representative workflow histories against the new workflow implementation. Use Temporal deployment/versioning or versioned task queues for incompatible changes; this project does not configure an automatic worker-version rollout strategy.
5. Canary a bounded traffic share with conservative budgets. Compare accepted outcomes, tool failures, queue delay and cost, not only HTTP success.
6. Promote or drain canary workers. Roll back to an image compatible with current histories and schema. Do not blindly delete workflow history or roll back a schema containing accepted actions.

In-flight workflows may outlive a release. Keep compatible old workers available when needed; record which build can process which histories. Graceful HTTP shutdown is configured, but forced worker termination is recovered by Temporal Activity retry, so all effects must retain idempotency.

## Secret rotation

Rotate OIDC keys at the identity provider with overlap. Roll provider/database/Temporal credentials via secrets and controlled restart; existing connections may retain old credentials until re-established. The MCP OAuth supplier refreshes expiring access tokens; rotating its client secret still requires refreshed application configuration/restart. Never rotate away the old credential before validating the new path. Exercise emergency revocation separately from routine rotation.
