#!/usr/bin/env bash
# Lets the app read and operate the screen, over USB, for glasses whose settings do not offer the switch.
# Other accessibility services stay on.
set -euo pipefail
ADB="${ADB:-$HOME/Library/Android/sdk/platform-tools/adb}"
mine="dev.aurapilot/dev.aurapilot.PilotService"
now="$("$ADB" shell settings get secure enabled_accessibility_services | tr -d '\r')"
[ "$now" = null ] && now=""
case ":$now:" in
  *":$mine:"* | *":dev.aurapilot/.PilotService:"*) echo "Already on."; exit ;;
esac
read -rp "Let the app read and operate every panel on the connected glasses? [y/N] " yes
[ "$yes" = y ] || exit 1
"$ADB" shell settings put secure enabled_accessibility_services "'${now:+$now:}$mine'"
"$ADB" shell settings put secure accessibility_enabled 1
echo "On. To turn it off, use the glasses' accessibility settings or uninstall the app."
