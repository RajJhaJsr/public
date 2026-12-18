# ADR-0001 — Use explicit Java orchestration for corrective outputs

**Status:** Accepted.

**Context:** We need to demonstrate generation, deterministic grading, independent LLM evaluation, corrective fact retrieval, repeated revisions, human review and audit without including unrelated RAG infrastructure.

**Decision:** Implement `CorrectiveWorkflow` as an explicit Java control loop. Keep generator, judge, optimizer and evidence source behind stable ports. Spring AI is responsible for model interaction and typed output in the local model profile.

**Rejected alternatives:**

1. A single unconstrained LLM agent that decides whether to approve itself: unacceptable for deterministically enforced banking requirements.
2. A generic workflow engine for a simple single-request flow: extra moving parts initially; consider Temporal when real long-running side effects and distributed durability are required.
3. A RAG/vector stack: unnecessary when authoritative data is already accessible through structured banking APIs.

**Consequences:** More explicit Java logic but clearer tests, bounded iteration, safer quality gates and easy substitution of local/integration models. Separate improvements to global prompts/models remain an offline engineering workflow.
