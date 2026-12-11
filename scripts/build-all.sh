#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_BUNDLE="/Applications/AirBridge.app"
CLI_BIN="$HOME/.local/bin/airbridge"
source "$REPO_DIR/version.properties"

echo "==> 1. Running Python core unit tests..."
python3 -m unittest discover -s "$REPO_DIR/core/tests" -v

echo "==> 2. Building macOS Glassmorphism App Bundle (v${VERSION_NAME})..."
mkdir -p "$HOME/.local/bin"
ln -sf "$REPO_DIR/bin/airbridge" "$CLI_BIN"
chmod +x "$REPO_DIR/bin/airbridge" "$CLI_BIN" "$REPO_DIR/scripts/build-macos-dmg.sh" "$REPO_DIR/scripts/make-icns.swift"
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
codesign --force --deep --sign - "$APP_BUNDLE"
touch "$APP_BUNDLE"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$APP_BUNDLE" 2>/dev/null || true
"$REPO_DIR/scripts/build-macos-dmg.sh" "$APP_BUNDLE" "$REPO_DIR/dist/AirBridge-macOS-v${VERSION_NAME}.dmg" "AirBridge v${VERSION_NAME}"

echo "==> 3. Running Android unit tests and building APK..."
cd "$REPO_DIR/android"
./gradlew test assembleDebug --offline

echo "Build complete: $APP_BUNDLE (v${VERSION_NAME}), $REPO_DIR/dist/AirBridge-macOS-v${VERSION_NAME}.dmg, and APK"
