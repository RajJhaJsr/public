#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
javac -d "$build" src/main/java/com/example/bankmemory/core/*.java src/test/java/com/example/bankmemory/CoreChecks.java
java -cp "$build" com.example.bankmemory.CoreChecks
