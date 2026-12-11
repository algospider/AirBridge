# Changelog

All notable changes to **AirBridge** follow [Semantic Versioning](https://semver.org/).

## [2.4.1] - 2026-12-12

### Improved
- **macOS Universal Binary (`arm64` + `x86_64`)**: Compiled `AirBridge.app` for both Apple Silicon and Intel Macs via a single shared `scripts/build-macos-app.sh` builder.
- **Reliable CI & Release Builds**: Enforced `-W error::ResourceWarning` on Python core tests and routed macOS build jobs to `macos-15-intel` to eliminate Apple Silicon queue timeouts.

## [2.4.0] - 2026-12-12

### Changed
- **Real-Time Wireless Storage Default (`auto_sync_enabled: false`)**: Disabled automatic background folder copying (`~/PhoneSync` ↔ `/sdcard`) by default so AirBridge provides pure live access to Phone (`~/Phone` in Finder) and Mac (`Mac Drive` in Android System Files) without duplicating folders between devices.
- **Refocused Mac & Android UIs**: Replaced automatic Sync CTAs in the macOS top bar & menu with **Open Finder (`~/Phone`)** and **Eject**, redesigned Tab 3 into **Drives & Privacy** with auto-mount / `.nomedia` / opt-in mirroring controls, and renamed Android Tab 3 from **Backup** to **Storage**.

## [2.3.0] - 2026-12-12

### Improved
- **Local-Drive-Class Android System Files Provider (`MacDocumentsProvider`)**: Added `Root.FLAG_LOCAL_ONLY`, `Root.FLAG_SUPPORTS_SEARCH`, `Root.COLUMN_MIME_TYPES = "*/*"`, and `Root.COLUMN_CAPACITY_BYTES` alongside `AVAILABLE_BYTES` so paired Mac storage displays full capacity and works inside `EXTRA_LOCAL_ONLY` app pickers and System Files (`DocumentsUI`) alongside Internal Storage.
- **Native Search & Rename in System Files**: Added `/api/v1/mac/search` and `/api/v1/mac/rename` endpoints in `MacShareServer` backed by `querySearchDocuments` and `renameDocument` in `MacDocumentsProvider`.
- **One-Tap Mac Drive Shortcut**: Added static launcher shortcut (`Mac Drive`) + home-screen pin action (`ShortcutManager.requestPinShortcut`) opening System Files straight to your Mac storage.

## [2.2.1] - 2026-12-12

### Fixed
- Guarded `mount_finder` and `unmount_finder` against `subprocess.TimeoutExpired` and fell back to `umount -f` so `airbridge stop` and `airbridge quit` never abort if a Finder WebDAV mount stalls.

## [2.2.0] - 2026-12-12

### Added
- **Native macOS App Icon (`AppIcon.icns`)**: Added procedural Retina squircle icon generator (`scripts/make-icns.swift`), `CFBundleIconFile`, `NSLocalNetworkUsageDescription`, `NSBonjourServices`, and `NSApp.applicationIconImage` registration so Finder, Dock, Spotlight, and App Switcher show the AirBridge glass mark natively.
- **macOS `.dmg` Installer (`AirBridge-macOS-v*.dmg`)**: Added `scripts/build-macos-dmg.sh` creating verified compressed `UDZO` disk images with an `Applications` symlink and custom `.VolumeIcon.icns` in both local builds and GitHub Releases.

### Improved
- **Zero-USB Wireless Onboarding in Mac UI**: Added Pair Token input and **Auto Discover** directly inside the **Connect Phone Over Wi-Fi** glass panel.
- **Native macOS UI Polish & Cleanliness**: Adjusted top header padding to clear macOS window traffic lights, added pointer hover illumination on buttons and dual-pane file rows, auto-reloaded Dual Files upon phone reconnect, and closed `PhoneClient` sockets cleanly (`ResourceWarning`-free test suite).

## [2.1.0] - 2026-12-12

### Improved
- **Self-Contained macOS App Bundle**: Bundled `bin/airbridge` and `core/` directly inside `AirBridge.app/Contents/Resources/` with bundle-first resolution in `DaemonController` so GitHub Release downloads work standalone without cloning the repo.
- **Zero-Buffering Streaming WebDAV Proxy**: Streamed large Finder `~/Phone` uploads and downloads in 128 KB chunks instead of loading full payloads into RAM.
- **Faster Parallel Discovery & Responsive Control API**: Probed ARP candidates concurrently (`discovery.py`) and prevented `/api/status` polls from blocking on full-LAN discovery when offline, plus structured JSON error handling and real phone model naming across macOS & WebDAV.
- **Accurate 3-Way Sync Baseline & Atomic Downloads**: Returned authoritative phone `mtimeMs` after uploads (`PUT /api/v1/file`) to prevent FUSE timestamp drift conflicts, added atomic temp-file writes in `MacApiClient.downloadFile`, serialized Android NSD service resolution, used O(1) `FileChannel.position` HTTP Range seeks, kept SAF HTTP connections pooled, and added MediaStore refresh on deletes.
- **Verified IP Pairing & Consistent Sorting**: Verified shared tokens during both Mac `POST /api/connect` and Android `probeMacPeer`, synced `A-Z / Newest / Largest` sort across both Dual Files panes, and added clear empty/error states.

## [2.0.0] - 2026-12-12

### Added
- Modular architecture split into `core/` (`airbridge_core` Python package), `macos/` (`AirBridgeMac` SwiftUI package), and `android/` (`config/`, `net/`, `saf/`, `ui/`).
- Frosted obsidian glassmorphism across both macOS (`VisualEffectGlass` + `AmbientGlassBackdrop`) and Android (`AtmosphericGlassBackdrop` + directional specular catchlights).
- **Android Files App (`DocumentsProvider`)** integration (`MacDocumentsProvider`) streaming Mac files over HTTP `Range` (`StorageManager.openProxyFileDescriptor`) without media backup.
- **`.nomedia` exclusion**: Sync skips nested `.nomedia` folders & `.thumbnails`, plus toggle to hide `/AirBridgeDrop` from phone Gallery / photo backups.
- Manual LAN IP quick-connect (`Connect Mac IP` / `airbridge connect`), dual file sorting (`A-Z`, `Newest`, `Largest`), and clean zero-background-battery `Stop` / `Quit`.
- Automated GitHub Actions CI & tagged multi-platform Releases (`v*.*.*`).
