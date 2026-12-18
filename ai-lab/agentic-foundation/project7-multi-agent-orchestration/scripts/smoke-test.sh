#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mvn clean package
java -jar target/project7-multi-agent-orchestration-1.0.0.jar --stage=all
java -jar target/project7-multi-agent-orchestration-1.0.0.jar --stage=report --scenario=outage --output=target/investigation.md
grep -q RECOVERED_WITH_SOURCE_GAP target/investigation.md
grep -q 'Contested claims' target/investigation.md
