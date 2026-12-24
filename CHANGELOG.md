# Changelog

All notable changes to **AirBridge** follow [Semantic Versioning](https://semver.org/).

## [3.2.0] - 2026-12-24

### Added
- **Zero-USB 1-Tap Wireless Pairing**: Scan local Wi-Fi from Mac (`Discover` mDNS + parallel ARP), click your phone, and tap **Approve** on the 6-digit confirmation prompt (`PairApprovalActivity`) — no USB cable, no ADB, and no manual hex token copy-paste.
- **Zero-USB Wi-Fi S25 Screen Mirror & Touch Control**: Native macOS `S25MirrorWindow` backed by Android `MediaProjection` (`S25ScreenService`) + `AccessibilityService` (`AirBridgeControlService`) supporting mouse click/drag-swipe, trackpad scroll, text input, and `Back` / `Home` / `Recents` / `Notifs` / `Lock` without USB debugging.
- **S25 Camera & Mic Everywhere on Mac**: Built a continuous in-memory `FrameBroadcaster` with CoreGraphics placeholder JPEG frames behind `http://127.0.0.1:8789/phone-cam.mjpg` (eliminating OBS FFmpeg `-5 Input/output error` hangs), persistent auto-reconnecting `PhoneMediaClient`, stateful `Use Everywhere (OBS Cam)` toggle + Camera Extension readiness indicator, and live `BlackHole 2ch` audio output hot-switching + `.command` installer.

### Fixed
- **S25 Camera2 & Microphone Stability**: Dynamically selected native `SCALER_STREAM_CONFIGURATION_MAP` JPEG output resolution (`<= 1280x960`) on Galaxy S25, switched `AudioRecord` to `AudioSource.MIC`, declared `FOREGROUND_SERVICE_MEDIA_PLAYBACK` + `MEDIA_PROJECTION`, and added real-time `"media_bridge"` SSE state pushes so Mac streams attach immediately after **Allow Stream** approval.
- **Clean Stop / Quit & Notification Deduplication**: Stopped OBS Virtual Camera helpers (`AirBridge-S25-Cam`), closed `S25MirrorWindow`, and stopped `S25ScreenService` on Stop/Quit; suppressed ongoing progress/background Android notifications and 10-second duplicate reposts across Android & macOS.

## [3.1.1] - 2026-12-24

### Fixed
- **Instant `/api/status` Polling When Phone Offline**: Stopped passive status checks from running blocking `adb connect` handshakes (`try_connect=False`) and tightened status probe timeouts so the macOS UI stays responsive (`Searching`) when Galaxy S25 is away from Wi-Fi.

## [3.1.0] - 2026-12-24

### Added
- **Extended Mac Display (`CGVirtualDisplay`) & Mac System Audio**: Extend your Mac onto the Galaxy S25 as a wireless 2nd display (`1600×900` HiDPI) alongside Mirror mode, complete with pinch/button zoom, quick-scroll controls, Mac remote keys (`Mute`, `Vol -`, `Vol +`, `Play/Pause`, `Lock`), and live Mac system audio playback.
- **External Webcam & Virtual Mic Automation**: Added OBS Virtual Camera scene automation (`AirBridge-S25-Cam.json` + System Extension status), `BlackHole 2ch` virtual mic bus detection/routing, and `1x–3x` S25 camera digital zoom + Flash/Torch controls.
- **Shared Scratchpad Notes, Recent S25 Photos & Battery Alerts**: Sync live notes between Mac and S25, browse newest DCIM/Pictures thumbnails from Mac with 1-click Copy/Save, and surface low/full (`<=15%` / `>=100%`) S25 battery alerts.

### Improved
- **Stop & Quit Lifecycle Reliability**: Instant SSE stream unblocking on shutdown, `SIGTERM -> SIGKILL` cleanup across lingering daemon/port listeners, `scrcpy` child teardown, full `MacMediaHostServer` session/socket teardown, bounded remote phone stop timeouts, Android active-socket closing, and cross-activity task cleanup.
- **macOS & Android UI Polish**: Added `Live` / `Stopped` status indicators, active streaming highlights (`S25 Cam`, `S25 Mic`, `Mac Mic`, `Flash`), split Mac volume controls (`Vol -` / `Vol +`), `40dp`+ Android touch targets, SwiftUI header truncation/layout stability, unified `ObsGlass` dividers, and complete VoiceOver/TalkBack accessibility labels.
- **Stale Finder Mount Auto-Recovery**: Detects broken `~/Phone` WebDAV vnodes (`os.listdir` probe) and unmounts/remounts automatically.

## [3.0.0] - 2026-12-24

### Added
- **Full Apple-Style Continuity Suite (macOS ↔ Galaxy S25)**:
  - **Universal Clipboard**: Bidirectional real-time text & image clipboard sync with SHA-256 origin deduplication, SQLite history, Mac `NSPasteboard` watcher, S25 focus auto-sync, Quick Settings Tile (`Sync Clip to Mac`), Share Sheet, and optional `AirBridge Clipboard Bridge` keyboard IME.
  - **Live Notification Mirroring & Inline Reply**: Android `NotificationListenerService` mirrors phone alerts with app icons and `RemoteInput` actions to macOS `UNUserNotificationCenter` and the Continuity Hub with bidirectional dismissal and per-app muting.
  - **SMS Messages, Calls & Contacts**: Read/search S25 SMS threads, send/reply to texts from Mac, view call logs and contacts, dial/answer/end calls (`TelecomManager`), and decline incoming calls with a custom SMS.
  - **Bidirectional Display & Control**: Launch `scrcpy` wireless S25 mirroring + touch/keyboard control from Mac, or open Mac's live `ScreenCaptureKit` desktop stream on S25 (`MacRemoteDisplayActivity`) with direct touch, trackpad mode, and `CGEvent` keyboard/shortcut control.
  - **Cross-Device Camera & Microphone**: Stream S25 Camera2 live to Mac (with flip/torch/snapshot + local `http://127.0.0.1:8789/phone-cam.mjpg` OBS/virtual-camera feed), stream Mac Camera to S25 (`MacCameraActivity`), route S25 48 kHz mic audio to Mac output/virtual buses + WAV recorder, and listen to Mac's live mic on S25.
  - **Handoff, AirDrop, Media Remote & Find My**: Bidirectional URL/browser-tab handoff, drag-and-drop AirDrop, Android Share Sheet (`AirBridge to Mac`), live Now Playing track/album art/transport controls, Find My S25 silent-bypass alarm + Ping Mac, and Menu Bar popover companion.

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
