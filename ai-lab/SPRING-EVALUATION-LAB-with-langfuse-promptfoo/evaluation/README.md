# Frozen baseline and CI gate

`baseline.demo.json` is frozen scripted control-flow evidence for CI. It contains no real-model validation and is deliberately separate from live baselines. Its three cases were captured from the bundled `v1` generation dataset with `local:v1` and `reply-v1`.

`baseline-provenance.json` records the one-time re-score after fixing the tracing decorator's model options, bounding generation, and enabling native JSON schema for the rubric judge. Every case output, decision and required-check status was compared with the previous artifact and remained identical. The new evaluator fingerprint records the changed implementation; normal candidate runs still never refresh the baseline.

Do not automatically replace this file after each candidate run. Investigate per-case changes, verify dataset/evaluator identity, review the evidence, and approve a new artifact deliberately. For real model release decisions, save a separately reviewed live baseline and set `EVAL_BASELINE` to that path on a model-enabled runner. Changing a dataset or evaluator requires re-scoring both versions under the new definitions.

## Run the gate locally

With the [scripted app running](../README.md#start-the-scripted-lab), run `.\lab.cmd ci` on Windows or `sh lab ci` on Linux or macOS. The default candidate uses `local:v1` and `reply-v2`. The CLI prints the gate result and writes `reports/local-ci-candidate.json` and `reports/local-ci-gate.json`. Exit `0` means accepted and exit `1` means blocked.

`EVAL_PROMPT`, `EVAL_MODEL`, and `EVAL_AGENT_VERSION` select the candidate. In PowerShell, set `$env:EVAL_AGENT_VERSION = 'omit-refund-v0'` before rerunning the gate to see the missing-refund rejection. Clear that setting to return to the default candidate.

For a live comparison, start a model-enabled app, set `EVAL_BASELINE` to the reviewed live artifact in the CLI terminal, and record the commit in `LAB_RELEASE` on the app.

## Run the gate in GitHub Actions

The [quality workflow](../.github/workflows/evaluation.yml) builds and tests the app, runs the scripted Promptfoo matrix and frozen gate, tests the deliberate regression, and uploads evidence. Install the workflow under the Git repository root's `.github/workflows/`. If the lab lives in a subdirectory, set the repository variable `EVALUATION_LAB_DIR=SPRING-EVALUATION-LAB`.

Require the workflow's `quality` status check in repository branch protection to block merges on a failed gate. [Local verification commands](../docs/JAVA-TOOLING.md#which-tests-to-run)
