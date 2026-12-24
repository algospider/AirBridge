# AirBridge 3.0 Continuity Implementation Plan

**Goal:** Build complete Apple-Continuity ecosystem features between macOS and Samsung Galaxy S25 inside AirBridge (`core`, `android`, `macos`, `scripts`).

**Spec:** `docs/superpowers/specs/2026-12-24-airbridge-continuity-design.md`

## Tasks
1. **Python Core Continuity Hub (`core/airbridge_core/`)**
   - Write failing unit tests in `core/tests/test_continuity.py` (RED).
   - Add `continuity.py` (thread-safe `ContinuityHub`, clipboard deduplication & history, notification cache + mute filter, active call/media/handoff/camera state, SSE broadcaster, macOS telemetry helper).
   - Extend `db.py` (SQLite persistence for clipboard history & continuity events), `config.py` (continuity settings & muted packages), `client.py` (PhoneClient continuity methods), `mac_share.py` (`/api/v1/continuity/*` + Mac telemetry), `daemon.py` (`/api/continuity/*` + SSE `/api/continuity/stream` + ADB/scrcpy helper endpoints), `cli.py` (`clipboard`, `notify`, `sms`, `call`, `ring`, `mirror`, `handoff`).
   - Verify all Python tests pass with `-W error::ResourceWarning`.

2. **Android Continuity Engine (`android/`)**
   - Write failing unit tests in `android/app/src/test/java/com/algospider/airbridge/ContinuityModelsTest.kt` (RED).
   - Add manifest permissions, `FileProvider`, `NotificationListenerService`, `ShareReceiverActivity`, `ClipboardSyncTileService`, `ClipboardRelayActivity`, `AirBridgeClipboardIme`, `ContinuityCameraActivity`, `RingAlarmActivity`, `SmsReceiver`, `CallStateReceiver`.
   - Implement modular Kotlin continuity components under `continuity/`: `ContinuityModels.kt`, `ContinuityHub.kt`, `AirBridgeNotificationListener.kt`, `SmsBridge.kt`, `CallBridge.kt`, `MediaBridge.kt`, `ClipboardBridge.kt`.
   - Expose `/api/v1/continuity/*` routes in `BridgeServer.kt` and Mac push helpers in `MacApiClient.kt`.
   - Update Compose Obsidian Glass UI (`AirBridgeDashboard`, `BridgeScreen`, `ContinuityScreen`, `GlassComponents`) with permissions readiness checklist, Universal Clipboard card, Handoff/AirDrop actions, Mac telemetry & Find Mac.
   - Verify `./gradlew testDebugUnitTest assembleDebug` passes cleanly.

3. **macOS SwiftUI Continuity Experience (`macos/`)**
   - Extend `BridgeModels.swift` with Continuity DTOs (`ClipboardItemDTO`, `PhoneNotificationDTO`, `SmsThreadDTO`, `SmsMessageDTO`, `CallLogDTO`, `ContactDTO`, `MediaStateDTO`, `CallStateDTO`, `ContinuityStateDTO`).
   - Add `Services/ContinuityServices.swift` (`ClipboardMonitor`, `MacNotificationBridge` using `UNUserNotificationCenter`, `ActiveTabResolver`, `MirrorLauncher` for `scrcpy`, `SoundAlert`).
   - Extend `DaemonController.swift` with SSE `/api/continuity/stream` client + all Continuity actions.
   - Add `Views/ContinuityHubView.swift`, `Views/MessagesCallsView.swift`, `Views/MenuBarPopoverView.swift`, and incoming-call overlay + drag-and-drop AirDrop support; update `HeaderAndTabs.swift`, `ContentView.swift`, `BridgeOverviewView.swift`, `SyncRulesView.swift`, `main.swift`.
   - Build Universal `AirBridge.app` and verify compilation & launch.

4. **Live End-to-End Verification & Polish**
   - Run `./scripts/build-all.sh`, install updated APK onto connected S25 (`SM-S931W`), pair/connect daemon, test live Continuity APIs (info, clipboard Mac↔S25, notifications, SMS/calls if permitted, ring/camera/handoff, Finder mount, Mac Drive SAF), inspect screenshots/state, run stretch craft pass, update `version.properties` (`3.0.0`), `CHANGELOG.md`, `README.md`, `scripts/bootstrap-usb.sh`.
