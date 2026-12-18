#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
mkdir -p target/offline-classes
javac -d target/offline-classes \
  src/main/java/com/example/paymentai/domain/*.java \
  src/main/java/com/example/paymentai/adapters/SyntheticPaymentBackend.java \
  src/main/java/com/example/paymentai/adapters/DemoModels.java \
  scripts/OfflineChecks.java
java -cp target/offline-classes OfflineChecks
