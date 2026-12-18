#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
jar=target/project4-guardrails-human-escalation-1.0.0.jar
[[ -f "$jar" ]] || { echo 'Run mvn clean package first'; exit 1; }
data=$(mktemp -d)
trap 'rm -rf "$data"' EXIT
run(){ java -jar "$jar" "--data=$data" --case=smoke "$@"; }
run --command=start --cents=25000 | grep WAITING_APPROVAL
run --command=resume | grep APPROVAL_REQUIRED
approval=$(grep '^approval=' "$data/smoke.properties" | cut -d= -f2-)
run --command=approve "--approval=$approval" | grep 'code=APPROVED'
run --command=resume | grep 'code=COMPLETED'
run --command=resume | grep 'code=ALREADY_COMPLETED'
run --command=approve "--approval=$approval" | grep 'code=STALE_DECISION'
echo 'Cross-process smoke test passed'
