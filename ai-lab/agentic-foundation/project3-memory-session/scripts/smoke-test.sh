#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
jar="$PWD/target/project3-memory-session-1.0.0.jar"
[[ -f "$jar" ]] || { echo 'Run mvn clean package first'; exit 1; }
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
run(){ java -jar "$jar" "$@"; }
run --command=start --session=smoke --budget=2 | tee start.log
grep -q 'PAUSED at checkpoint' start.log
run --command=resume --session=smoke --budget=6 | tee resume.log
[[ $(grep -c '^COMMITTED ' resume.log) -eq 4 ]]
run --command=history --session=smoke | tee history.log
grep -q '1250.75' history.log
run --command=fork --session=smoke --child=branch
run --command=resume --session=branch --source-version=2 | tee branch.log
[[ $(grep -c '^COMMITTED ' branch.log) -eq 3 ]]
grep -q 'REFUNDED' branch.log
run --command=show --session=smoke | tee parent.log
grep -q 'PENDING' parent.log
run --stage=all
printf '\nFramework smoke checks passed.\n'
