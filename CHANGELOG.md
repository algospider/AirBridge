# Changelog

All notable changes to **AirBridge** follow [Semantic Versioning](https://semver.org/).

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
