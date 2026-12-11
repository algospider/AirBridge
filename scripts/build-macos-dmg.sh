#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 3 ]]; then
  echo "Usage: $0 <app_bundle> <out_dmg> <volume_title>"
  exit 1
fi

APP_BUNDLE="$1"
OUT_DMG="$2"
VOL_TITLE="$3"

REPO_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
STAGE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/airbridge-dmg.XXXXXX")"
trap 'rm -rf "$STAGE_DIR"' EXIT

mkdir -p "$(dirname "$OUT_DMG")"
cp -R "$APP_BUNDLE" "$STAGE_DIR/AirBridge.app"
ln -s /Applications "$STAGE_DIR/Applications"

ICON_SRC="$APP_BUNDLE/Contents/Resources/AppIcon.icns"
if [[ -f "$ICON_SRC" ]]; then
  cp "$ICON_SRC" "$STAGE_DIR/.VolumeIcon.icns"
  if command -v SetFile >/dev/null 2>&1; then
    SetFile -a C "$STAGE_DIR" 2>/dev/null || true
  fi
fi

rm -f "$OUT_DMG"
hdiutil create \
  -volname "$VOL_TITLE" \
  -srcfolder "$STAGE_DIR" \
  -ov \
  -format UDZO \
  -imagekey zlib-level=9 \
  "$OUT_DMG" >/dev/null

hdiutil verify "$OUT_DMG" >/dev/null
echo "Built & verified DMG: $OUT_DMG"
