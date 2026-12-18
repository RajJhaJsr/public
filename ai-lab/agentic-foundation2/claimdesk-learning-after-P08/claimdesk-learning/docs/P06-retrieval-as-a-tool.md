# P06 - Retrieval as a tool (RAG)

Use case: Mei Lin (PH-005) asks *"A storm blew my garden fence down. Is it covered, and how long do I
have to report it?"* The answer is in Kestrel Mutual's policy wording, which no model has ever seen,
and the wording **changed** when her policy renewed on 1 Dec 2026.

```
mvn test -Dtest=P06*
mvn test -Dtest=P06RetrievalTest#stage3*
```

## What you'll learn

- A model knows nothing about your private documents: retrieval finds the relevant pieces and puts them into the prompt.
- Embeddings turn text into vectors, so "burst pipe" finds "Escape of water" with no word in common. Chunks carry metadata (product, version, in-force date, section) that you can filter on.
- Classic RAG (an advisor that retrieves before every call) vs agentic RAG (a search tool the model calls when it needs it, once per topic, with its own focused query).
- The wording that applies is the version in force **on the loss date**, chosen by code and enforced with a metadata filter. Dates go into the answer.
- Grounding: every sentence cites a retrieved chunk, code checks the citations, and "nothing found" is a valid, safe answer.

## The concept in 2 minutes

```
 INDEXING (once)                                   ANSWERING (agentic RAG, every question)
 policy-wording-home-2024-v1.txt ─┐                 user: "fence blew down on 2026-11-26 ..."
 policy-wording-home-2025-v2.txt ─┤                   │
        PolicyIndexer.chunk       │                   ▼
   one Document per section  ◄────┘                 model ──tool_use──► search_policy_wording(query, PH-005, 2026-11-26)
   text + metadata {product,                                              │ code: policy in force on 2026-11-26 = POL-H-2003
   version, inForceFrom, section, title}                                 │       -> filter version == 'HOME-2024-v1'
        │ EmbeddingModel.embed(chunk)                                     ▼
        ▼                                          SimpleVectorStore.similaritySearch(query, topK 3, min score, filter)
   SimpleVectorStore  ═════════════════════════════════►  [HOME-2024-v1#s5 0.86]  -> tool result (chunks + ids)
   (id, text, metadata, vector)                                           │
                                                   model ──tool_use──► search again: "how long to report a claim"
                                                                          │
                                                   model ──end_turn──► one sentence per line, each "[source: <chunk id>]"
                                                                          │
                                                   CoverageAnswer.check: every source retrieved? cover claimed with no source?
                                                                          │ pass -> send   fail -> SAFE_REPLY (adjuster)
```

Similarity search: embed the query, compute the cosine similarity with every stored vector (that passes
the filter), keep the top-k above a threshold. Close vectors = similar meaning.

**Classic RAG** puts a retrieval advisor in front of every call: embed the user message, search, paste
the chunks into the user message. Simple and predictable, but it searches even for "thanks!", it
searches once with the user's own words (two topics in one question get one search), and it uses the
whole question as the query.

**Agentic RAG** gives the model a search **tool**. The model decides whether it needs to search, writes a
short query per topic, and can search again with a better query. Code still decides **what may be
searched** (here: which policy version), because the model only supplies the query text.

## How it maps to Spring AI

| Concept | Spring AI 2.1 | In this project |
|---|---|---|
| Embedding model (the seam) | `EmbeddingModel` (`call(EmbeddingRequest)`, `embed(Document)`, `dimensions()`) | `core/MockEmbeddingModel` |
| Chunk | `Document` (id, text, metadata map, score after a search) | `PolicyIndexer.chunk` |
| Vector store | `VectorStore`, `SimpleVectorStore.builder(embeddingModel).build()`; `add(docs)` embeds each chunk | `PolicyIndexer.buildStore` |
| Search | `SearchRequest.builder().query().topK().similarityThreshold().filterExpression()` | `PolicySearchTool.search` |
| Metadata filter | `FilterExpressionBuilder` (`b.and(b.eq(..), b.eq(..)).build()`) or a text filter `"version == 'HOME-2025-v2'"` | tool (builder), stage 2b (text) |
| Classic RAG | `QuestionAnswerAdvisor` (artifact `spring-ai-vector-store-advisor`); per-call filter via `FILTER_EXPRESSION` param; retrieved docs in response metadata `RETRIEVED_DOCUMENTS` | stage 2 |
| Modular RAG | `RetrievalAugmentationAdvisor` + `VectorStoreDocumentRetriever` + `ContextualQueryAugmenter` (artifact `spring-ai-rag`); also query transformers/expanders and post-processors | stage 4d |
| Agentic RAG | an ordinary `@Tool` method that calls the vector store; ChatClient's ToolCallingAdvisor runs the loop | `PolicySearchTool`, `CoverageAssistant` |
| Grounding check | none built in: plain Java after the call | `CoverageAnswer.check` |

Verified in the 2.1 sources: `SimpleVectorStore` throws "Vectors cannot have zero norm" for an all-zero
vector; `SearchRequest` defaults are topK 4 and threshold 0.0 (accept all); `QuestionAnswerAdvisor`'s
default template pastes `Document::getText` only (no metadata); `ContextualQueryAugmenter` defaults to
`allowEmptyContext = false`, which **replaces** the user's query with "The user query is outside your
knowledge base. Politely inform the user that you can't answer it."

New dependencies: `spring-ai-vector-store`, `spring-ai-vector-store-advisor`, `spring-ai-rag` (all from the BOM).
Core changes (backward compatible): `MockEmbeddingModel`; `MockRule.thenAnswerWith(Function<Prompt,String>)`;
policy POL-H-2005 (Mei Lin's renewal onto HOME-2025-v2 from 2026-12-01); fixture `policy-wording-home-2024-v1.txt`.

## Stage walkthrough

### Stage 1 - embeddings, similarity and chunking
Run `mvn test -Dtest=P06RetrievalTest#stage1*`.
Expected: the 12 chunk ids of HOME-2025-v2 with their metadata; then
`'A burst pipe soaked my kitchen floor' -> water_escape=1.00` and a table of similarities where
`0.98 HOME-2025-v2#s6 Escape of water and oil` wins while every other section scores 0.00. The
question and the title share no word, so a keyword search would have missed it. Unknown text maps to `other=1.00`.
Breakpoint: `MockEmbeddingModel.vectorOf` - watch the vector fill up word by word.
Change and predict: add `"kitchen"` to the `water_escape` list. Does the score change? (No: the vector is
normalised, so more hits on the same single dimension still point the same way.) Then add it to
`building` instead and predict the new score.

### Stage 2 - classic RAG with the retrieval advisor
Expected: 2a retrieves `HOME-2024-v1#s5 0.86` **and** `HOME-2025-v2#s5 0.72`; the model sees two
contradicting paragraphs with no version labels and blends them ("covered up to GBP 1,500.00, but ...
not covered unless the main building ..."). 2b passes `FILTER_EXPRESSION = "version == 'HOME-2025-v2'"`
and gets one coherent answer. 2c: "Thanks" still costs an embedding call and 86 input tokens instead of ~7.
Breakpoint: `QuestionAnswerAdvisor.before` - inspect `augmentedUserText`.
Change and predict: set `topK(4).similarityThreshold(0.0)` (the defaults). How many chunks does "Thanks"
retrieve now? (Four random ones: with threshold 0 everything "matches", at score 0.00.)

### Stage 3 - search_policy_wording as a tool, version in force on the loss date
Expected: for 2026-11-26 the trace shows three model calls: `tool_use` (fence query), `tool_use`
(reporting query), `end_turn`. The tool prints `policy POL-H-2003, wording HOME-2024-v1`; the answer quotes
"up to GBP 1,500.00" and "within 60 days". For 2026-12-08 the same question goes to POL-H-2005 /
HOME-2025-v2: "unless the main building is damaged" and "within 30 days". Both answers start with the
loss date, policy, version and in-force date. "Thanks" causes no search and no embedding call.
Breakpoint: `PolicySearchTool.search` on the `filter` line; then `policyInForce`.
Change and predict: ask with loss date 2025-06-01. (No HOME policy of PH-005 was in force: `found 0`
with a note to refer to an adjuster; no version is guessed.)

### Stage 4 - every sentence cited; the no-answer path
Expected: 4a prints each sentence with its resolved source (`HOME-2025-v2#s5 = wording HOME-2025-v2
(in force from 2025-03-01), section 5 'Storm and flood'`) and `grounded=true`. 4b: the overconfident
model cites `HOME-2024-v1#s5` (a real section, but of the wrong version, so it was never retrieved) and
adds an uncited sentence; two PROBLEM lines and the customer gets `SAFE_REPLY`. 4c: the pond question
finds nothing (`found:0`), the careful reply says so and refers to an adjuster; the overconfident one
claims cover and is blocked. 4d: the `RetrievalAugmentationAdvisor` replaces the empty-context query
with its "outside your knowledge base" instruction - note that the model no longer sees the question at all.
Breakpoint: `CoverageAnswer.check`.
Change and predict: make `overconfidentFenceAnswer` cite `HOME-2025-v2#s9` (a real v2 section that the
search did not return). Grounded? (No: "retrieved in this conversation" is the rule, not "exists".)

## Common mistakes and how the code avoids them

| Mistake | Here |
|---|---|
| Searching all versions and letting the model sort it out | code picks the policy in force on the loss date and filters on its version |
| Using today's date or the newest wording | `policyInForce(holder, lossDate)` |
| Metadata thrown away before the model sees it | the tool returns id, version, in-force date, section and title per chunk |
| Threshold 0 (the default) | `MIN_SCORE = 0.35`, so "nothing relevant" really returns nothing |
| Empty result treated as an error, or papered over with a guess | `found = 0` + a note; the no-answer reply is a valid outcome |
| Trusting citations because they look right | `CoverageAnswer.check` compares every source with what the tool actually returned |
| Chunks that split a rule from its exception | one chunk per section, so "we cover storm" and "not fences unless..." stay together |
| Letting the model choose the customer or version | the model only supplies the query text; holder id comes from the system prompt (login) |

## Real model vs this mock (SIMULATION notes)

- **Embeddings.** Real models produce ~1,000 learned dimensions that capture meaning, synonyms and
  paraphrases in many languages. The mock has 16 hand-named concept dimensions and word lists, so you can
  read a vector; it is blind to every word not in a list ("koi", "heatwave").
- **Scores.** Real similarity scores cluster (often 0.6-0.9 for anything vaguely related), so thresholds
  must be tuned per model on real questions (P9). The mock's 0.00-vs-0.98 split is far cleaner than reality.
- **Writing from context.** A real model reads the chunks and paraphrases them, which is where misreading
  creeps in. The mock quotes the first sentence containing the key words.
- **Blending (stage 2a).** Given two unlabeled, contradicting paragraphs, a real model often merges them
  or picks one at random. The mock always merges, to make the risk visible.
- **Overconfidence (stage 4).** Real models sometimes add "general knowledge" or remember an older
  document. The mock's overconfident script does it on purpose so the check has something to catch.

## What production would add

- An ingestion pipeline: document readers (PDF/Word), structure-aware splitting, re-indexing when a wording changes, deleting old chunks by filter.
- A persistent vector store (pgvector, OpenSearch, ...) instead of `SimpleVectorStore` in memory.
- Hybrid search (keywords + vectors) and a reranker for exact terms like section numbers and amounts.
- Query rewriting / expansion (`RewriteQueryTransformer`, `MultiQueryExpander`) for vague questions.
- Citation checks that also compare the quoted text with the chunk text, not just the id.
- Retrieval evaluation (recall@k on labelled questions, P9) and threshold tuning per embedding model.
- Endorsements and the policy schedule (personal limits) retrieved alongside the generic wording.

## Self-check questions

1. **Why does the version filter live in code, not in the system prompt?** The model would follow it most of the time, not always (P4). Wrong cover is a compliance problem, so code chooses the version from the loss date and the model cannot widen the search.
2. **What is the difference between "found 0" and a tool error?** "Found 0" means the search worked and the wording says nothing about the topic: a valid answer ("I can't confirm cover, an adjuster will reply"). An error means we could not search, and we must not tell the customer the wording is silent (P3).
3. **Why does "Thanks" cost more with classic RAG?** The advisor runs before every call: one embedding call, one search, and its template wraps even an empty context around the message.
4. **Why include the section title in the chunk text but keep the version in metadata?** The title helps similarity ("Storm and flood"); the version is for exact filtering and citing, and would only add noise to the vector.
5. **The model cites a real section of the right product. Why can the check still reject it?** It must be a chunk retrieved in this conversation. A real section of the wrong version (or one never searched) means the model wrote from memory, not from evidence.

## Interview questions

1. **"When would you choose classic RAG over agentic RAG?"** Classic when every request needs the same kind of context (a docs Q&A bot) and you want one predictable search per call with no extra round trip. Agentic when only some turns need documents, questions span several topics, or the model should refine its query; it costs extra model calls and needs tool-design care.
2. **"How do you stop a RAG system from mixing up document versions?"** Store version and effective dates as chunk metadata; decide in code which version applies (e.g. the policy term covering the loss date); apply it as a vector-store filter; return version and dates with every chunk; put dates in the answer; and check that citations refer to retrieved chunks.
3. **"How do you handle questions the documents don't answer?"** Use a real similarity threshold so irrelevant chunks are not returned, treat an empty result as a valid outcome, tell the model explicitly what to do (say so, don't guess, escalate), and enforce it with an output check that blocks cover promises with no source.
