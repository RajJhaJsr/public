#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac --release 21 -d "$OUT" $(find src/main/java/com/example/research/core -name '*.java') src/test/java/com/example/research/CoreChecks.java
java -cp "$OUT" com.example.research.CoreChecks
