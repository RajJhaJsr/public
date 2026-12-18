# Supported Markdown contract

The lab chooses a narrow, testable format for understandable code.

| Element | Behavior |
|---|---|
| One H1 title at the start | Required |
| H2 sections | Required; each is a parent |
| H3 subsections | Optional; define child grouping boundaries |
| Text directly below H2 | Supported with the H2 heading path |
| H4–H6 | Rejected; extend the parser if needed |
| Paragraphs | Atomic blocks, packed within a subsection |
| Numbered/bullet lists | Whole blocks; no dependency-aware step splitting |
| Fenced code | Preserved with fences; code hashes are not headings |
| GFM tables | Preserved; oversized tables split into complete row groups |
| Scope/notes | Put paragraphs in the same table subsection; they repeat with split table fragments |
| Complex oversized table mixtures | Rejected; use one H3 subsection per table |
| Unsupported top-level blocks | Rejected explicitly rather than dropped |
| Images | Markdown may be retained, but no image understanding or retrieval |
| Unstructured input | Rejected |
| CRLF/CR line endings | Normalize to LF before parsing and hashing |

The parser detects structure, not the business meaning of arbitrary footnotes. Exceptions in a different section need additional retrieval or explicit references.

## Add a document

Save this as `src/main/resources/knowledge/example-procedure.md` and restart:

```markdown
# Example Procedure

## Recovery procedure

### Prerequisites

Obtain approval from the operations lead before recovery.

### Steps

1. Pause intake.
2. Record the last acknowledged message.
3. Perform the approved recovery action.

### Restriction

Do not start recovery during settlement close.
```

Inspect `/api/children?documentId=example-procedure`, then compare retrieval for `recovery steps`.

## Budgets and provenance

Limits are **characters**, not model tokens. Child limits include heading paths; model task prefixes add a few more characters. Context limits include source labels/locations; the final prompt also includes system instructions and the question. Use model-specific tokenization before generalizing this design to arbitrary production documents.

Oversized individual paragraphs, lists, code blocks, table rows with required context, and parents produce actionable errors. The custom chunker does not silently truncate. Ollama embedding requests explicitly disable truncation too.

IDs include the document filename-derived ID, a 12-character SHA-256 content-version prefix, and ordinal parent/child numbers. Any source change produces new IDs. This is a learning identifier scheme, not a cryptographic integrity guarantee.

Source line numbers are one-based inclusive bounds. Split-table ranges cover the original subsection because repeated headers/notes may be non-contiguous; they do not assert every intermediate line appears in the fragment.

There is no mutable ingestion endpoint. Restart builds an immutable source catalog and index. Production systems additionally need authorization, atomic index publication, stable source identity, and permission/deletion propagation.
