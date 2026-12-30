#!/usr/bin/env sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
PID_FILE="$ROOT/logs/application.pid"
[ ! -f "$PID_FILE" ] && { echo "No managed process"; exit 0; }
PID=$(cat "$PID_FILE")
case "$PID" in *[!0-9]*|'') echo "Invalid PID file" >&2; exit 1;; esac
if kill -0 "$PID" 2>/dev/null; then kill "$PID"; fi
rm -f "$PID_FILE"
echo "Stopped $PID"
