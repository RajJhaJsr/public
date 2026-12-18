#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
javac --release 21 -d "$work" src/main/java/com/example/batch/core/*.java
java -cp "$work" com.example.batch.core.BatchLab
