# Security and trust boundaries

**Demo only:** `X-Demo-Principal` is not authentication. The `X-Reviewer-Token` is a local secret substitute for a real identity provider. The default token is intentionally insecure. Do NOT expose this configuration on any public network.

Production requirements:

- OAuth2/OIDC authenticated principals and role-scoped claims, not caller-supplied customer identifiers.
- Object-level ACL checks on every payment lookup and detail fetch.
- Read-only payment tools for this project. An LLM should never be trusted to authorize money movement.
- Treat user text, API responses, and all model outputs as untrusted inputs.
- Validate structured field assertions deterministically; never use self-reported confidence as authorization.
- Network egress restrictions, secrets manager, request size caps, transport TLS, rate limits, resource quotas.
- Minimize PII in telemetry; the demo stores verbatim questions, facts and outputs in local DB for teaching. Replace with encrypted evidence references, retention policy and RBAC before handling real data.
- Ensure reviewer separation-of-duties, audit lineage and immutable or append-only security logs.
- Threat model prompt injection, data exfiltration, approval bypass and model-judging bias.
