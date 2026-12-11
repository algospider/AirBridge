#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APK_PATH="$REPO_DIR/android/app/build/outputs/apk/debug/app-debug.apk"
CLI_BIN="$HOME/.local/bin/airbridge"
APP_BUNDLE="/Applications/AirBridge.app"

mkdir -p "$HOME/.local/bin" "$HOME/Phone" "$HOME/PhoneSync"

# Remove any legacy KeepAlive LaunchAgent so quitting AirBridge leaves 0 background processes
launchctl bootout "gui/$(id -u)/com.algospider.airbridge.daemon" 2>/dev/null || true
rm -f "$HOME/Library/LaunchAgents/com.algospider.airbridge.daemon.plist"

ln -sf "$REPO_DIR/bin/airbridge" "$CLI_BIN"
chmod +x "$REPO_DIR/bin/airbridge" "$CLI_BIN"

echo "==> Building /Applications/AirBridge.app (Modular SwiftUI Glassmorphism)..."
source "$REPO_DIR/version.properties"
rm -rf "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/MacOS" "$APP_BUNDLE/Contents/Resources"
cp "$REPO_DIR/macos/Info.plist" "$APP_BUNDLE/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString ${VERSION_NAME}" "$APP_BUNDLE/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleVersion ${VERSION_CODE}" "$APP_BUNDLE/Contents/Info.plist"
swift "$REPO_DIR/scripts/make-icns.swift" "$APP_BUNDLE/Contents/Resources/AppIcon.icns"
cp -R "$REPO_DIR/bin" "$REPO_DIR/core" "$APP_BUNDLE/Contents/Resources/"
find "$APP_BUNDLE/Contents/Resources/core" -name "__pycache__" -type d -exec rm -rf {} + 2>/dev/null || true
chmod +x "$APP_BUNDLE/Contents/Resources/bin/airbridge"
swiftc -O \
  "$REPO_DIR/macos/Sources/AirBridgeMac/Theme/"*.swift \
  "$REPO_DIR/macos/Sources/AirBridgeMac/Models/"*.swift \
  "$REPO_DIR/macos/Sources/AirBridgeMac/Services/"*.swift \
  "$REPO_DIR/macos/Sources/AirBridgeMac/Views/"*.swift \
  "$REPO_DIR/macos/Sources/AirBridgeMac/App/main.swift" \
  -o "$APP_BUNDLE/Contents/MacOS/AirBridgeApp" \
  -framework AppKit -framework SwiftUI -framework Foundation
codesign --force --deep --sign - "$APP_BUNDLE" 2>/dev/null || true
touch "$APP_BUNDLE"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$APP_BUNDLE" 2>/dev/null || true

if [[ -f "$APK_PATH" ]]; then
  echo "==> Provisioning Galaxy device via USB..."
  "$CLI_BIN" bootstrap-usb --apk "$APK_PATH" || true
fi

echo "==> Launching AirBridge Mac App..."
open -a "$APP_BUNDLE" || true

echo "Done. App: $APP_BUNDLE | CLI: $CLI_BIN | Finder Drive: $HOME/Phone"
