#!/usr/bin/env bash
# Hands the Muse SDK token to the app over USB. It is typed hidden and never shown or put on a command line.
set -euo pipefail
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
read -rsp "SDK token (hidden): " token; echo
[[ "$token" =~ ^mgst_[A-Za-z0-9_-]{43}$ ]] || { echo "That is not an SDK token (mgst_...)." >&2; exit 1; }
printf '%s' "$token" | "$ADB" shell "run-as dev.aurapilot sh -c 'umask 077; cat > files/sdk_token.txt'"
echo "Sent. Open the app on the glasses: it encrypts the token and removes the copy."
