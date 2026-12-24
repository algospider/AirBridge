# AirBridge 3.0 Continuity Design Spec (macOS ↔ Samsung Galaxy S25)

## Intent & Goal
Upgrade AirBridge from a dual wireless storage bridge into a full **Apple Continuity-grade macOS ↔ Samsung Galaxy S25 ecosystem bridge** over local Wi-Fi (plus optional ADB/scrcpy integration for live screen & camera mirroring), preserving zero cloud dependency, zero unwanted media duplication, constant-time token authentication, and zero-battery clean exit.

## Success Criteria
1. **Universal Clipboard (Mac ↔ S25)**: Text and image clipboard sync with SHA-256 origin deduplication (no echo loops), history log, Mac `NSPasteboard` real-time monitor, and S25 foreground + Quick Settings Tile trampoline + optional Clipboard Keyboard IME + Share Sheet sync.
2. **Live Notification Mirroring & Inline Reply**: Android `NotificationListenerService` mirrors app notifications with app icons, action buttons, and `RemoteInput` inline reply to Mac `UNUserNotificationCenter` + in-app feed + menu bar popover, with bidirectional dismissal and per-app mute.
3. **Messages (SMS/MMS Threads) & Phone Calls Continuity**: Mac reads S25 SMS threads, searches contacts, sends/replies to SMS, displays incoming/active call banners, places/answers/declines calls (`TelecomManager`), and declines with SMS.
4. **Handoff, AirDrop, Media Remote & Find My**: Bidirectional URL/tab handoff, Android Share Sheet → Mac AirDrop/Clipboard, Mac drag-and-drop → S25 Drop, live Now Playing album art + transport + volume control, Find My S25 silent-bypass alarm + Ping Mac, and live dual battery/Wi-Fi/DND telemetry.
5. **S25 Mirroring & Continuity Camera**: 1-click S25 display mirroring and camera-as-webcam window via `scrcpy` + ADB, plus zero-ADB **"Take Photo / Scan Document from S25"** straight into Mac Clipboard & Desktop.

## Constraints & Honest Platform Boundaries
- **No cloud servers**: Everything runs over the paired LAN (`8787` on S25, `8788` on Mac, `127.0.0.1:8765` Mac UI control API) with existing `X-AirBridge-Token` constant-time auth.
- **Android 10–17 background clipboard restriction**: Android blocks background apps from silently reading `ClipboardManager`. AirBridge solves this cleanly via three sanctioned mechanisms: (a) automatic sync whenever AirBridge is focused/opened, (b) 1-tap Quick Settings Tile / Notification Action (`ClipboardRelayActivity`), and (c) optional lightweight `AirBridgeKeyboardService` (`InputMethodService`) + Share Sheet.
- **macOS `UNUserNotificationCenter`**: Requires running from signed `.app` bundle with `CFBundleIdentifier` (`AirBridge.app` is already bundled & ad-hoc signed).
- **Screen Mirroring / Virtual Camera**: Real-time full display mirroring with mouse/keyboard uses `scrcpy` + wireless ADB (built into AirBridge Mirror controls). Zero-ADB Continuity Camera uses `ContinuityCameraActivity` on S25 streaming captured photos/scans over HTTPS/HTTP directly to Mac clipboard.

## Architecture Approach (Chosen)
**Event-Driven Dual-Endpoint Continuity Bus over existing authenticated HTTP channels + Mac UI SSE stream**:
- **Phone → Mac Push (`POST /api/v1/continuity/event` on Mac `:8788`)**: Low-latency real-time push from S25 for notifications, call state changes, incoming SMS, media session updates, clipboard pushes, handoff URLs, camera captures, and Find Mac pings.
- **Mac → Mac UI Live Stream (`GET /api/continuity/stream` SSE + `/api/continuity/state` on `127.0.0.1:8765`)**: SwiftUI subscribes once for sub-50ms updates without tight polling, driving `UNUserNotificationCenter`, `NSPasteboard`, incoming call banners, and menu bar popover state.
- **Mac → Phone Actions (`POST /api/v1/continuity/*` on S25 `:8787`)**: Direct authenticated endpoints for notification reply/action/dismiss, SMS send/threads, call dial/answer/end/log, contacts search, clipboard push, media control, handoff open, camera capture trigger, ring S25, and DND toggle.
- **SQLite Persistence (`sync.db`)**: Extends `SyncDatabase` with `continuity_clipboard`, `continuity_notifications`, `continuity_events`, and `muted_packages` rules in `config.json`.
