#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mvn clean package
output=$(mktemp)
trap 'rm -f "$output"' EXIT
java -jar target/project6-workflow-multipass-review-1.0.0.jar --stage=all > "$output"
cat "$output"
for i in $(seq 1 13); do grep -Fq "=== Stage 6.$i ===" "$output"; done
grep -Fq 'HUMAN_REVIEW | F-RENEWAL' "$output"
grep -Fq 'DISMISSED | F-OWNER' "$output"
grep -Fq 'Agent (model-driven tool selection): COMPLETED' "$output"
echo 'Smoke checks passed'
