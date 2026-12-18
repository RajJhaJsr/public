#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
javac --release 21 -d "$build" src/main/java/com/example/invoice/core/*.java src/test/java/com/example/invoice/CoreChecks.java
java -cp "$build" com.example.invoice.CoreChecks
