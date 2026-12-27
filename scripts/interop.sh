#!/usr/bin/env bash
# Runs the app's Muse client against Meta's own protocol code. Usage: MUSE_SDK=<muse-gadget-sdk checkout> interop.sh
set -euo pipefail
cd "$(dirname "$0")/.."
work="$(mktemp -d)"; trap 'kill $server 2>/dev/null || true; rm -r "$work"' EXIT
PYTHONPATH="${MUSE_SDK:?path to a muse-gadget-sdk checkout}/linux/src" uv run -q --no-project --isolated --python 3.12 \
  --with websockets --with cryptography python scripts/fake_muse.py > "$work/port" &
server=$!
for _ in $(seq 100); do [ -s "$work/port" ] && break; sleep 0.2; done
FAKE_MUSE_PORT="$(cat "$work/port")" ./gradlew --console=plain testDebugUnitTest --tests '*LinkInteropTest' --rerun
wait $server
