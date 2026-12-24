#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -x /opt/homebrew/opt/openjdk@21/bin/java ]]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
fi
export PATH="${JAVA_HOME:?Set JAVA_HOME to JDK 21}/bin:$PATH"
docker info --format 'Docker {{.ServerVersion}}'
mkdir -p target
(cd frontend && npm ci --prefer-offline --no-audit --no-fund && npm test && npm run build) | tee target/frontend-check.log
sh mvnw verify 2>&1 | tee target/verify.log
chrome="/Applications/Google Chrome.app/Contents/MacOS/Google Chrome"
if [[ -x "$chrome" ]]; then export FLOWFORGE_CHROME="$chrome"; fi
sh mvnw -Dtest=ProcessBenchmark test 2>&1 | tee target/process.log
