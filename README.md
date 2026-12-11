# AirBridge

[![CI](https://github.com/algospider/AirBridge/actions/workflows/ci.yml/badge.svg)](https://github.com/algospider/AirBridge/actions/workflows/ci.yml)
[![Release](https://img.shields.io/github/v/release/algospider/AirBridge?display_name=tag)](https://github.com/algospider/AirBridge/releases)
![macOS](https://img.shields.io/badge/macOS-14%2B-7CC6F8)
![Android](https://img.shields.io/badge/Android-10%2B-5CE0A8)

Zero-cable **Android ↔ macOS real-time dual wireless storage bridge** — built with modular Python (`airbridge_core`), native macOS SwiftUI glassmorphism, Jetpack Compose frosted UI, live Finder WebDAV drive mounting (`~/Phone`), and **Android System Files (`DocumentsProvider`)** integration with **zero automatic folder duplication**.

Companion minimal Android launcher: [algospider/KansoLauncher](https://github.com/algospider/KansoLauncher).

---

## Install from Releases

Download the latest binaries directly from **[GitHub Releases](https://github.com/algospider/AirBridge/releases/latest)**:

| Platform | Asset | Notes |
| --- | --- | --- |
| **macOS 14+** | `AirBridge-macOS-v*.dmg` *(recommended)* / `.zip` | Drag-to-Applications installer containing self-contained `AirBridge.app` (`AppIcon.icns`, bundled Python core & CLI) |
| **Android 10+** | `AirBridge-Android-v*-release.apk` | Signed APK with WebDAV server, SAF Files provider, tile, and widget |
| **Core CLI** | `airbridge-core-v*.tar.gz` | Standalone `airbridge_core` package + scripts |

> First-time setup pairs macOS and Android with a 32-character shared token — drag `AirBridge.app` from the `.dmg`, enter your phone IP (or click **Auto Discover**) and paste the Pair Token directly in **Connect**, or run `./scripts/bootstrap-usb.sh` once over USB.

---

## Core Capabilities

- **Dual Real-Time Wireless Storage (No Duplicate Copies)**
  - **Mac → Phone**: Mount live Android storage natively in Finder at `~/Phone` over loopback-authenticated **WebDAV Class 2** (streaming 128 KB chunks cleanly without buffering multi-GB videos in RAM), or browse/transfer individual files manually in **Dual Files** with shared **A-Z / Newest / Largest** sorting.
  - **Phone → Mac**: Browse Mac folders natively inside Android's **System Files (`DocumentsUI`)** app and standard Android file pickers (`MacDocumentsProvider`, `com.algospider.airbridge.documents`) alongside Internal Storage — with total/free capacity reporting, filename search (`/api/v1/mac/search`), rename, on-demand HTTP `Range` streaming (`StorageManager.openProxyFileDescriptor`), and a pinnable **Mac Drive** home shortcut — or inside AirBridge's **Mac Files** tab. *(Note: Google's separate Play Store "Files by Google" app restricts third-party non-root `DocumentsProvider` drives, whereas Android System Files, KansoLauncher `>files`, and Android app file pickers display Mac storage directly.)*
- **`.nomedia` Privacy & Zero Unwanted Media Backup**
  - Automatic folder mirroring is **off by default (`auto_sync_enabled: false`)** so AirBridge never duplicates phone or Mac folders in the background unless explicitly turned on.
  - Accessing Mac files through Android's **System Files** provider keeps them on your Mac — never scanned into Gallery or backed up to Google Photos.
  - Toggle **Hide Drop folder from Gallery (`.nomedia`)** and **Hide `.nomedia` & `.thumbnails` folders** in **Storage** / **Drives & Privacy**.
- **Optional Folder Mirror (`~/PhoneSync` ↔ `/sdcard`)**
  - Off by default; enable in **Drives & Privacy** (or `airbridge sync`) only when you want SQLite-backed folder mirroring with `.conflict-*` preservation.
- **Fast Discovery & Zero-Battery Quit Lifecycle**
  - Auto-discovers over mDNS (`_airbridge._tcp` / `_airbridge-mac._tcp`), ADB `wlan0`, and parallel ARP probing, plus token-verified **Connect IP** fallback.
  - Non-blocking Mac control API (`127.0.0.1:8765`), no persistent `KeepAlive` LaunchAgent on Mac, and `autoStart = false` default on Android. **Quit** cleanly unmounts `~/Phone`, shuts down the daemon & `dns-sd`, and stops the Android foreground service.

---

## Architecture

```
AirBridge/
├── .github/workflows/
│   ├── ci.yml                 # Python tests, macOS SwiftUI bundle, Android tests & APKs
│   └── release.yml            # Multi-platform GitHub Release (APK + macOS .zip + Core + SHA-256)
├── version.properties         # Shared SemVer source (VERSION_NAME / VERSION_CODE)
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
│       ├── config/            # BridgeModels, BridgeConfig (.nomedia + LAN/token probe)
│       ├── net/               # BridgeServer (WebDAV Class 2 + O(1) Range), MacApiClient
│       ├── saf/               # MacDocumentsProvider (Android Files + HTTP Range)
│       └── ui/                # theme (GlassTheme), components, screens, AirBridgeDashboard
└── scripts/
    ├── build-all.sh           # Runs Python + Android tests and builds self-contained AirBridge.app + .dmg + APK
    ├── build-macos-dmg.sh     # Packages compressed AirBridge-macOS.dmg with Applications symlink & volume icon
    ├── make-icns.swift        # Generates Retina squircle AppIcon.icns via native CoreGraphics/iconutil
    ├── bootstrap-usb.sh       # USB ADB initial pairing & Wireless ADB provisioning
    └── release.sh             # SemVer bump, changelog update, annotated tag & push
```

---

## Build from Source & CLI Reference

### Prerequisites

- **macOS 14+** with Xcode Command Line Tools (`swiftc`) and **Python 3.10+**
- **Java 21** + **Android SDK** (for building the APK locally)
- **ADB** (`brew install android-platform-tools`) only if using USB auto-pairing

### Build & Pair

```bash
git clone https://github.com/algospider/AirBridge.git
cd AirBridge

# 1. Run Python + Android tests and build /Applications/AirBridge.app + Android APK
./scripts/build-all.sh

# 2. Optional: pair a USB-connected Android phone once (installs APK & provisions shared token)
./scripts/bootstrap-usb.sh
```

### CLI Commands

```bash
airbridge status              # Phone telemetry, LAN IP, and ~/Phone Finder mount status
airbridge connect [ip]        # Auto-discover or manually connect to phone IP
airbridge discover            # Discover phone on Wi-Fi (mDNS / ADB / parallel ARP)
airbridge sync [--dry-run]    # Run or preview incremental 3-way folder sync
airbridge mount               # Mount phone storage wirelessly in Finder (~/Phone)
airbridge unmount             # Unmount ~/Phone Finder volume
airbridge stop                # Unmount Finder & stop Mac daemon (0% idle CPU)
airbridge quit                # Stop daemon, unmount ~/Phone, and quit AirBridge.app
airbridge cleanup-clutter     # Archive stray root .xml dumps on phone to /sdcard/AirBridgeTrash
```

---

## Security & Sync Safeguards

- Both Android (`8787`) and Mac (`8788`) servers enforce constant-time token verification (`hmac.compare_digest` / `MessageDigest.isEqual`).
- `MacShareServer` enforces strict root containment and blocks sensitive Mac directories/files (`.ssh`, `.gnupg`, `.aws`, `.kube`, `.airbridge`, `.android`, `.docker`, `.npm`, `.gradle`, `.cache`, `Library`, `.env`, keys/keystores).
- File downloads and uploads write atomically via `.airbridge_tmp_*` staging files before replacing destinations.
- `Camera` (`DCIM/Camera`) and `Downloads` (`Download`) rules default to **opt-in (`enabled: false`)** to prevent unexpected multi-gigabyte transfers until enabled.

---

## Versioning & Automated Releases

Releases follow **Semantic Versioning** from [`version.properties`](version.properties):

```bash
./scripts/release.sh 2.1.0
```

Running `release.sh` updates `version.properties`, syncs Python metadata and [`CHANGELOG.md`](CHANGELOG.md), builds and tests locally, tags `vX.Y.Z`, and triggers [`.github/workflows/release.yml`](.github/workflows/release.yml) to publish **Android APKs**, self-contained **macOS `.dmg` & `.zip`**, **core tarball**, and **SHA-256 checksums**.
