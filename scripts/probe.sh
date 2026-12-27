#!/usr/bin/env bash
# Usage: probe.sh read | tap <text> | scroll [up|down] | shot | muse <command> [json]
# Env:   PKG=<package> limits the target app, VIA=gesture uses coordinates instead of node actions.
set -euo pipefail
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
OUT="$(cd "$(dirname "$0")/.." && pwd)/out"
cmd="${1:?read | tap <text> | scroll [up|down] | shot | muse <command> [json]}"
args=(--es cmd "$cmd" --es via "${VIA:-node}")
[ -n "${PKG:-}" ] && args+=(--es pkg "$PKG")
case "$cmd" in
  tap) args+=(--es text "${2:?text to tap}") ;;
  nodes|wake-muse) ;;
  muse) args+=(--es text "${2:?command}" --es params "${3:-{\}}") ;;
  scroll) args+=(--es to "${2:-down}") ;;
esac
mkdir -p "$OUT"
# adb joins its arguments into one remote command line, so quote each for the device shell.
"$ADB" shell "am broadcast -n dev.aurapilot/.CommandReceiver $(printf '%q ' "${args[@]}")"
"$ADB" exec-out run-as dev.aurapilot cat files/result.json | tee "$OUT/$cmd.json"
if [ "$cmd" = shot ]; then
  "$ADB" exec-out run-as dev.aurapilot tar -c -C files shots | tar -x -C "$OUT"
fi
