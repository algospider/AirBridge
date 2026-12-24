#!/usr/bin/env bash
set -euo pipefail

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_BUNDLE="/Applications/AirBridge.app"
CLI_BIN="$HOME/.local/bin/airbridge"
source "$REPO_DIR/version.properties"

echo "==> 1. Running Python core unit tests..."
python3 -W error::ResourceWarning -m unittest discover -s "$REPO_DIR/core/tests" -v

echo "==> 2. Building Universal macOS App Bundle + DMG (v${VERSION_NAME})..."
mkdir -p "$HOME/.local/bin"
ln -sf "$REPO_DIR/bin/airbridge" "$CLI_BIN"
chmod +x "$REPO_DIR/bin/airbridge" "$CLI_BIN" "$REPO_DIR/scripts/build-macos-app.sh" "$REPO_DIR/scripts/build-macos-dmg.sh" "$REPO_DIR/scripts/make-icns.swift"
"$REPO_DIR/scripts/build-macos-app.sh" "$APP_BUNDLE"
"$REPO_DIR/scripts/build-macos-dmg.sh" "$APP_BUNDLE" "$REPO_DIR/dist/AirBridge-macOS-v${VERSION_NAME}.dmg" "AirBridge v${VERSION_NAME}"

echo "==> 3. Running Android unit tests and building APKs..."
cd "$REPO_DIR/android"
./gradlew test assembleDebug assembleRelease --offline

echo "Build complete: $APP_BUNDLE (v${VERSION_NAME}), $REPO_DIR/dist/AirBridge-macOS-v${VERSION_NAME}.dmg, and APK"
