# Changelog

All notable changes to **AirBridge** follow [Semantic Versioning](https://semver.org/).

## [2.0.0] - 2026-12-12

### Added
- Modular architecture split into `core/` (`airbridge_core` Python package), `macos/` (`AirBridgeMac` SwiftUI package), and `android/` (`config/`, `net/`, `saf/`, `ui/`).
- Frosted obsidian glassmorphism across both macOS (`VisualEffectGlass` + `AmbientGlassBackdrop`) and Android (`AtmosphericGlassBackdrop` + directional specular catchlights).
- **Android Files App (`DocumentsProvider`)** integration (`MacDocumentsProvider`) streaming Mac files over HTTP `Range` (`StorageManager.openProxyFileDescriptor`) without media backup.
- **`.nomedia` exclusion**: Sync skips nested `.nomedia` folders & `.thumbnails`, plus toggle to hide `/AirBridgeDrop` from phone Gallery / photo backups.
- Manual LAN IP quick-connect (`Connect Mac IP` / `airbridge connect`), dual file sorting (`A-Z`, `Newest`, `Largest`), and clean zero-background-battery `Stop` / `Quit`.
- Automated GitHub Actions CI & tagged multi-platform Releases (`v*.*.*`).
