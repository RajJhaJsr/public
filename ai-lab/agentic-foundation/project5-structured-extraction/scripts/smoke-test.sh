#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mvn clean package
java -jar target/project5-structured-extraction-1.0.0.jar --stage=all
