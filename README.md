# AirBridge (`Phone <-> Mac Wireless Sync`)

Production modular cross-platform suite for zero-cable **Android <-> macOS** file sync, Finder WebDAV mounting (`~/Phone`), native **Android Files app (`DocumentsProvider`)** Mac browsing, `.nomedia` privacy filtering, and clean zero-battery **Stop & Quit** lifecycle — styled across macOS and Android with shared frosted obsidian glassmorphism.

## Repository Structure

```
AirBridge/
├── bin/airbridge                  # CLI entrypoint symlinked to ~/.local/bin/airbridge
├── core/                          # Modular Python sync & server package (airbridge_core)
│   ├── pyproject.toml
│   ├── airbridge_core/
│   │   ├── config.py              # Config, ignore rules, path/safety defaults
│   │   ├── db.py                  # SQLite sync baselines & transfer log
│   │   ├── client.py              # Pooled HTTP/1.1 PhoneClient (proxy-free)
│   │   ├── discovery.py           # mDNS (dns-sd), ADB & ARP wireless discovery
│   │   ├── sync_engine.py         # 3-way conflict-safe planner & .nomedia scanner
│   │   ├── webdav_proxy.py        # Loopback WebDAV proxy & Finder mount_webdav
│   │   ├── mac_share.py           # Authenticated MacShareServer (Range, HEAD, stat)
│   │   ├── daemon.py              # Control API (127.0.0.1:8765), mDNS & USB bootstrap
│   │   └── cli.py                 # airbridge CLI commands
│   └── tests/test_sync_engine.py
├── macos/                         # Native macOS SwiftUI glassmorphism app (Package.swift)
│   ├── Package.swift
│   ├── Info.plist
│   └── Sources/AirBridgeMac/      # Theme / Models / Services / Views / App
├── android/                       # Modular Kotlin + Jetpack Compose + SAF app
│   └── app/src/main/java/com/algospider/airbridge/
│       ├── config/                # BridgeModels, BridgeConfig (.nomedia + LAN probe)
│       ├── net/                   # BridgeServer (WebDAV2 + REST), MacApiClient
│       ├── saf/                   # MacDocumentsProvider (Android Files app + Range)
│       └── ui/                    # theme (GlassTheme), components, screens, dashboard
└── scripts/
    ├── build-all.sh               # Runs Python + Android tests and builds .app + APK
    └── bootstrap-usb.sh           # USB ADB provisioning & wireless setup
```

## Build & Run

```bash
chmod +x scripts/build-all.sh scripts/bootstrap-usb.sh
./scripts/build-all.sh
./scripts/bootstrap-usb.sh
```

## CLI Quick Reference

```bash
airbridge status        # Phone telemetry, IP, and Finder mount status
airbridge connect [ip]  # Discover or manually connect to phone
airbridge sync          # Run incremental 3-way sync now
airbridge stop          # Unmount Finder & stop daemon (0% background drain)
airbridge quit          # Stop daemon, unmount ~/Phone, and quit AirBridge.app
```
