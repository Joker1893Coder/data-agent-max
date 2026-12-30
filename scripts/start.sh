#!/usr/bin/env sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
JAR="$ROOT/data-agent-max-app/target/data-agent-max.jar"
PORT=${MAX_PORT:-8065}
JAVA=${JAVA:-java}
VERSION=$($JAVA -version 2>&1 | head -n 1)
case "$VERSION" in *'version "21'*) ;; *) echo "JDK 21 required: $VERSION" >&2; exit 1;; esac
if [ ! -f "$JAR" ]; then
  (cd "$ROOT" && ./mvnw -f data-agent-max-app/pom.xml -DskipTests package)
fi
mkdir -p "$ROOT/logs" "$ROOT/data" "$ROOT/tmp"
cd "$ROOT"
nohup "$JAVA" "-Djava.io.tmpdir=$ROOT/tmp" -jar "$JAR" >"$ROOT/logs/application.log" 2>"$ROOT/logs/application-error.log" &
PID=$!
echo "$PID" >"$ROOT/logs/application.pid"
i=0
while [ "$i" -lt 120 ]; do
  if ! kill -0 "$PID" 2>/dev/null; then echo "Startup failed; inspect logs/" >&2; exit 1; fi
  if command -v curl >/dev/null 2>&1 && curl -fsS "http://127.0.0.1:$PORT/api/system/health" >/dev/null 2>&1; then
    echo "Data Agent Max: http://127.0.0.1:$PORT"
    exit 0
  fi
  i=$((i+1)); sleep 2
done
echo "Health check timed out (PID $PID)" >&2
exit 1
