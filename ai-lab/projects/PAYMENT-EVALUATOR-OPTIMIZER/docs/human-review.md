# Human review workflow

A case in `HUMAN_REVIEW` is not an accepted customer response. It records why automatic quality control could not accept the output.

- `PENDING`: reviewer has not decided.
- `APPROVED`: reviewer accepted an explicitly submitted corrected answer; execution becomes `REVIEW_ACCEPTED`.
- `REJECTED`: reviewer rejects; execution becomes `REVIEW_REJECTED`.
- A duplicate review decision is a no-op, protected by a SQL `WHERE status='PENDING'` precondition.
- Review DB updates run in a transaction.
- Operators can separately store `ACCEPT`, `NEEDS_REVISION`, or `OVERRIDE` outcome feedback for offline model improvement.

**No refund/payment modification is authorized by these review endpoints.** In production require OIDC/RBAC, two-person controls for sensitive actions, audit of human identities, and independent business-transaction approval if implementing side effects.
