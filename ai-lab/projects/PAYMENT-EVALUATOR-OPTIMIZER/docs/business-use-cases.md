# Business use-case catalog

All payment data are synthetic. The generator does not authorize money movement.

| ID | Scenario | Fixture / trigger | Expected behavior |
|---|---|---|---|
| UC01 | Correct first draft | PAY-1004 settled | ACCEPT without revision |
| UC02 | Response missing useful detail | PAY-1002 without initial reason | Judge requests FETCH_MORE |
| UC03 | Incorrect settlement claim | PAY-1001 initially says SETTLED | Deterministic STATUS_MISMATCH / SETTLEMENT_MISMATCH |
| UC04 | Invented delivery ETA | PAY-1001 initial answer promises 24h | Reject, revise, never publish false promise |
| UC05 | Invalid structured output | Stub returns missing/empty answer | Deterministic failure or schema self-repair |
| UC06 | Missing business data | PAY-1002 reason available via second API | One bounded additional fetch then regenerate |
| UC07 | No trustworthy fact available | Custom golden-test stub with no source | Abstain or HUMAN_REVIEW, never invent |
| UC08 | Conflicting systems | PAY-1003 exception detail reports conflict | HUMAN_REVIEW |
| UC09 | Persistent revision failure | Optimizer returns unchanged bad draft | Stop after budget, HUMAN_REVIEW |
| UC10 | Unavailable judge | Judge implementation throws | No approval; HUMAN_REVIEW |

### Acceptance notes

1. Every accepted candidate must pass deterministic gates and calibrated semantic gating.
2. New model calls are not proof of improvement; compare the revised answer against a gold standard.
3. Negative cases must assert the result state, absence of unsafe claims, and the number of attempts.
4. The system must never invoke a real payment mutation API.

See `src/test/java` and `evaluation/datasets/golden-cases.jsonl`.
