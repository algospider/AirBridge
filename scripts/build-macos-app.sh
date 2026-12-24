#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "Usage: $0 <output_app_bundle>"
  exit 1
fi

APP_BUNDLE="$1"
REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$REPO_DIR/version.properties"

TMP_BIN="$(mktemp -d "${TMPDIR:-/tmp}/airbridge-univ.XXXXXX")"
trap 'rm -rf "$TMP_BIN"' EXIT

rm -rf "$APP_BUNDLE"
mkdir -p "$APP_BUNDLE/Contents/MacOS" "$APP_BUNDLE/Contents/Resources"
cp "$REPO_DIR/macos/Info.plist" "$APP_BUNDLE/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleShortVersionString ${VERSION_NAME}" "$APP_BUNDLE/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :CFBundleVersion ${VERSION_CODE}" "$APP_BUNDLE/Contents/Info.plist"

swift "$REPO_DIR/scripts/make-icns.swift" "$APP_BUNDLE/Contents/Resources/AppIcon.icns"

cp -R "$REPO_DIR/bin" "$REPO_DIR/core" "$APP_BUNDLE/Contents/Resources/"
find "$APP_BUNDLE/Contents/Resources/core" -name "__pycache__" -type d -exec rm -rf {} + 2>/dev/null || true
chmod +x "$APP_BUNDLE/Contents/Resources/bin/airbridge"

SWIFT_SRCS=(
  "$REPO_DIR/macos/Sources/AirBridgeMac/Theme/"*.swift
  "$REPO_DIR/macos/Sources/AirBridgeMac/Models/"*.swift
  "$REPO_DIR/macos/Sources/AirBridgeMac/Services/"*.swift
  "$REPO_DIR/macos/Sources/AirBridgeMac/Views/"*.swift
  "$REPO_DIR/macos/Sources/AirBridgeMac/App/main.swift"
)

FRAMEWORKS="-framework AppKit -framework SwiftUI -framework Foundation -framework UserNotifications -framework CryptoKit -framework ScreenCaptureKit -framework AVFoundation -framework CoreMedia -framework CoreVideo -framework CoreImage -framework CoreAudio -framework AudioToolbox -framework ApplicationServices"
swiftc -O -target arm64-apple-macos14.0 "${SWIFT_SRCS[@]}" -o "$TMP_BIN/AirBridgeApp-arm64" $FRAMEWORKS
swiftc -O -target x86_64-apple-macos14.0 "${SWIFT_SRCS[@]}" -o "$TMP_BIN/AirBridgeApp-x86_64" $FRAMEWORKS
lipo -create "$TMP_BIN/AirBridgeApp-arm64" "$TMP_BIN/AirBridgeApp-x86_64" -output "$APP_BUNDLE/Contents/MacOS/AirBridgeApp"

codesign --force --deep --sign - "$APP_BUNDLE"
touch "$APP_BUNDLE"
/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister -f "$APP_BUNDLE" 2>/dev/null || true
echo "Built Universal macOS bundle: $APP_BUNDLE (v${VERSION_NAME})"
