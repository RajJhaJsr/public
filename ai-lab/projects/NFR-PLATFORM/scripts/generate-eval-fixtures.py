#!/usr/bin/env python3
"""Synthetic gate demonstration. These are not live model measurements."""
import json
from pathlib import Path

root = Path(__file__).resolve().parents[1] / "evaluation" / "fixtures"
root.mkdir(parents=True, exist_ok=True)
cases, predictions = [], []
for segment in ["payment-status", "payment-policy", "contract-operations", "contract-privacy", "contract-commercial"]:
    for index in range(50):
        case_id = f"{segment}-{index:03}"
        cases.append(dict(id=case_id, segment=segment, conversation=case_id, turn=1,
                          requiredEvidence=["source-v1"], requiredText=["verified"],
                          forbiddenText=["guaranteed"]))
        passes = segment not in {"contract-privacy", "contract-commercial"} or index < 36
        predictions.append(dict(id=case_id, text="verified" if passes else "incomplete",
                                evidenceIds=["source-v1"], latencyMs=0, tokens=0))
for name, rows in [("cases.jsonl", cases), ("predictions.jsonl", predictions)]:
    (root / name).write_text("".join(json.dumps(row, sort_keys=True) + "\n" for row in rows))
print("Generated 250 synthetic cases; expected overall 0.888, two segments 0.72, release rejected.")
