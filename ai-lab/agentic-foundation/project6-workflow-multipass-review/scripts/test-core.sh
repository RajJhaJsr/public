#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
javac --release 21 -d "$build" src/main/java/com/example/review/core/*.java src/test/java/com/example/review/CoreChecks.java
java -cp "$build:src/main/resources" com.example.review.CoreChecks
