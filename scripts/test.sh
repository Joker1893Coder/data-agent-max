#!/usr/bin/env sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT"
./mvnw -f data-agent-max-app/pom.xml test
if command -v node >/dev/null 2>&1 && [ -f data-agent-max-app/src/test/ui/scripts/run-tests.mjs ]; then
  node data-agent-max-app/src/test/ui/scripts/run-tests.mjs
  node data-agent-max-app/src/test/ui/scripts/check.mjs
fi
