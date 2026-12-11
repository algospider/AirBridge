# AirBridge

[![CI](https://github.com/algospider/AirBridge/actions/workflows/ci.yml/badge.svg)](https://github.com/algospider/AirBridge/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/algospider/AirBridge?display_name=tag)](https://github.com/algospider/AirBridge/releases)
![macOS](https://img.shields.io/badge/macOS-14%2B-7CC6F8)
![Android](https://img.shields.io/badge/Android-10%2B-5CE0A8)

Zero-cable, conflict-safe **Android ↔ macOS dual wireless storage bridge** — built with modular Python (`airbridge_core`), native macOS SwiftUI glassmorphism, Jetpack Compose frosted UI, native Finder WebDAV drive mounting (`~/Phone`), and **Android system Files (`DocumentsProvider`)** integration with **`.nomedia` exclusion**.

Companion minimal Android home launcher: [algospider/KansoLauncher](https://github.com/algospider/KansoLauncher).

---

## Core Capabilities

- **Dual Wireless Storage Access**
  - **Mac → Phone**: Mount full Android storage natively in Finder at `~/Phone` over loopback-authenticated **WebDAV Class 2**, or manage files in the dual-pane Mac app.
  - **Phone → Mac**: Access Mac storage directly inside Android's system **Files** app (`MacDocumentsProvider`, `com.algospider.airbridge.documents`) using on-demand HTTP `Range` streaming (`StorageManager.openProxyFileDescriptor`) or inside AirBridge's **Mac Files** tab.
- **`.nomedia` Privacy & Zero Unwanted Media Backup**:
  - Sync skips nested directories marked with `.nomedia` as well as `.thumbnails`.
  - Accessing Mac files through Android's system **Files** provider keeps them on your Mac — never scanned by Samsung Gallery or backed up to Google Photos.
  - Toggle **Hide Drop folder from Gallery (`.nomedia`)** to place `.nomedia` inside `/sdcard/AirBridgeDrop`.
- **Conflict-Safe 3-Way Sync (`~/PhoneSync` ↔ `/sdcard`)**: SQLite-backed baseline tracking preserves concurrent edits with timestamped `.conflict-*` copies rather than overwriting data.
- **Zero-Battery Stop & Quit Lifecycle**: No persistent `KeepAlive` LaunchAgent on Mac and `autoStart = false` default on Android. Tapping **Quit** unmounts `~/Phone`, terminates `airbridge` & `dns-sd`, and stops the Android foreground service.
- **Reliable Auto-Discovery + Manual Pair**: Automatic `mDNS` (`_airbridge._tcp` / `_airbridge-mac._tcp`), ADB `wlan0`, and ARP resolution plus one-tap **Connect IP** fallback across routers and hotspots.

---

## Architecture

```
AirBridge/
├── .github/workflows/
│   ├── ci.yml                 # Python tests, macOS SwiftUI build, Android unit tests & APKs
│   └── release.yml            # Multi-platform GitHub Release (APK + macOS .zip + Core + SHA-256)
├── version.properties         # Shared SemVer version source (VERSION_NAME / VERSION_CODE)
├── CHANGELOG.md
├── bin/airbridge              # CLI wrapper
├── core/                      # Modular Python package (airbridge_core)
│   ├── pyproject.toml
│   ├── airbridge_core/        # config, db, client, discovery, sync_engine, webdav_proxy, mac_share, daemon, cli
│   └── tests/test_sync_engine.py
├── macos/                     # Modular SwiftUI macOS Glassmorphism App (Package.swift)
│   └── Sources/AirBridgeMac/  # Theme, Models, Services, Views, App
├── android/                   # Modular Kotlin + Compose + SAF Android App
│   └── app/src/main/java/com/algospider/airbridge/
│       ├── config/            # BridgeModels, BridgeConfig (.nomedia + LAN probe)
│       ├── net/               # BridgeServer (WebDAV Class 2 + REST), MacApiClient
│       ├── saf/               # MacDocumentsProvider (Android Files + HTTP Range)
│       └── ui/                # theme (GlassTheme), components, screens, AirBridgeDashboard
└── scripts/
    ├── build-all.sh           # Runs Python + Android tests and builds AirBridge.app + APK
    ├── bootstrap-usb.sh       # USB ADB initial pairing & Wireless ADB provisioning
    └── release.sh             # SemVer bump, changelog update, annotated tag & push
```

---

## Quick Start

```bash
git clone https://github.com/algospider/AirBridge.git
cd AirBridge

# 1. Build macOS app bundle, CLI symlink, and Android APK + run all unit tests
./scripts/build-all.sh

# 2. Pair a USB-connected Android device once (installs APK & provisions secure 32-char token)
./scripts/bootstrap-usb.sh
```

### CLI Commands

```bash
airbridge status        # Phone telemetry, LAN IP, and ~/Phone Finder mount status
airbridge connect [ip]  # Auto-discover or manually connect to phone IP
airbridge sync          # Run incremental 3-way folder sync immediately
airbridge mount         # Mount phone wirelessly in Finder (~/Phone)
airbridge stop          # Unmount Finder & stop Mac daemon (0% idle CPU)
airbridge quit          # Stop daemon, unmount ~/Phone, and quit AirBridge.app
```

---

## Security & Sync Safeguards

- Both Android (`8787`) and Mac (`8788`) servers enforce constant-time shared token verification (`hmac.compare_digest` / `MessageDigest.isEqual`).
- `MacShareServer` enforces strict root containment and blocks sensitive Mac directories/files (`.ssh`, `.gnupg`, `.aws`, `Library`, `.env`, keys/keystores).
- `Camera` (`DCIM/Camera`) and `Downloads` backup rules default to **opt-in (`enabled: false`)** to prevent multi-gigabyte surprises until enabled.

---

## Versioning & Automated Releases

Releases follow **Semantic Versioning** from [`version.properties`](version.properties):

```bash
./scripts/release.sh 2.1.0
```

Running `release.sh` updates `version.properties`, syncs Python package metadata and [`CHANGELOG.md`](CHANGELOG.md), builds & tests locally, tags `v2.1.0`, and triggers [`.github/workflows/release.yml`](.github/workflows/release.yml) to build and attach **Android APKs**, **macOS `AirBridge.app.zip`**, **core tarball**, and **SHA-256 checksums**.
