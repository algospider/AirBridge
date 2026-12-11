#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="$REPO_DIR/android/app/build/outputs/apk/debug/app-debug.apk"
CLI_BIN="$HOME/.local/bin/airbridge"
APP_BUNDLE="/Applications/AirBridge.app"

mkdir -p "$HOME/.local/bin" "$HOME/Phone"

# Remove any legacy KeepAlive LaunchAgent so quitting AirBridge leaves 0 background processes
launchctl bootout "gui/$(id -u)/com.algospider.airbridge.daemon" 2>/dev/null || true
rm -f "$HOME/Library/LaunchAgents/com.algospider.airbridge.daemon.plist"

ln -sf "$REPO_DIR/bin/airbridge" "$CLI_BIN"
chmod +x "$REPO_DIR/bin/airbridge" "$CLI_BIN" "$REPO_DIR/scripts/build-macos-app.sh"

echo "==> Building /Applications/AirBridge.app (Universal SwiftUI Glassmorphism)..."
"$REPO_DIR/scripts/build-macos-app.sh" "$APP_BUNDLE"

if [[ -f "$APK_PATH" ]]; then
  echo "==> Provisioning Android device via USB..."
  "$CLI_BIN" bootstrap-usb --apk "$APK_PATH" || true
fi

echo "==> Launching AirBridge Mac App..."
open -a "$APP_BUNDLE" || true

echo "Done. App: $APP_BUNDLE | CLI: $CLI_BIN | Finder Drive: $HOME/Phone"
