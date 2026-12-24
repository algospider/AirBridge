import Foundation

struct SyncFolderConfig: Identifiable, Codable {
    let id: String
    let local: String
    let remote: String
    var mode: String
    var enabled: Bool
}

struct AirBridgeConfigDTO: Codable {
    let device_name: String
    let host: String
    let port: Int
    let mount_point: String
    let sync_root: String
    let auto_sync_enabled: Bool
    let auto_mount_finder: Bool
    let skip_nomedia: Bool?
    let continuity: ContinuitySettingsDTO?
    let folders: [SyncFolderConfig]
}

struct ContinuitySettingsDTO: Codable {
    var clipboard_sync: Bool
    var notification_sync: Bool
    var sms_sync: Bool
    var call_sync: Bool
    var media_sync: Bool
    var handoff_auto_open: Bool
    var dnd_sync: Bool
    var muted_notification_packages: [String]
}

struct PhoneInfoDTO: Codable {
    let model: String
    let manufacturer: String
    let android: String
    let ip: String
    let port: Int
    let batteryLevel: Int
    let batteryCharging: Bool
    let totalBytes: Int64
    let freeBytes: Int64
    let usedBytes: Int64
    let clutterCount: Int?
}

struct MacInfoDTO: Codable {
    let name: String
    let platform: String
    let shareRoot: String
    let totalBytes: Int64
    let usedBytes: Int64
    let freeBytes: Int64
    let ip: String?
    let port: Int?
    let batteryLevel: Int?
    let batteryCharging: Bool?
    let hasBattery: Bool?
    let wifiSsid: String?
}

struct TransferHistoryItem: Identifiable, Codable {
    var id: String { "\(ts)-\(profile_id)-\(rel_path)-\(op)" }
    let ts: Int64
    let profile_id: String
    let op: String
    let rel_path: String
    let bytes: Int64
    let bytesHuman: String
}

struct ClipboardItemDTO: Identifiable, Codable {
    var id: String { "\(hash)-\(tsMs)" }
    let tsMs: Int64
    let origin: String
    let kind: String
    let hash: String
    let mime: String
    let text: String
    let imageBase64: String
}

struct NotificationActionDTO: Identifiable, Codable {
    var id: Int { index }
    let index: Int
    let title: String
    let hasRemoteInput: Bool
    let remoteInputLabel: String?
}

struct PhoneNotificationDTO: Identifiable, Codable {
    var id: String { key }
    let key: String
    let pkg: String
    let appName: String
    let title: String
    let text: String
    let bigText: String?
    let subText: String?
    let postTime: Int64
    let clearable: Bool
    let isOngoing: Bool
    let actions: [NotificationActionDTO]
    let appIconBase64: String?
}

struct CallStateDTO: Codable {
    let state: String
    let number: String
    let displayName: String
    let tsMs: Int64
}

struct MediaStateDTO: Codable {
    let isPlaying: Bool
    let title: String
    let artist: String
    let album: String?
    let packageName: String?
    let appName: String?
    let artBase64: String?
    let durationMs: Int64?
    let positionMs: Int64?
}

struct HandoffItemDTO: Codable {
    let origin: String
    let kind: String
    let url: String?
    let text: String?
    let title: String?
    let filePath: String?
    let tsMs: Int64
}

struct CameraCaptureDTO: Codable {
    let requestId: String
    let mode: String
    let localPath: String
    let bytes: Int64
    let mime: String
    let imageBase64: String?
    let tsMs: Int64
}

struct PhoneTelemetryDTO: Codable {
    let batteryLevel: Int?
    let batteryCharging: Bool?
    let dndEnabled: Bool?
    let tsMs: Int64?
}

struct MirrorCapabilitiesDTO: Codable {
    let adbAvailable: Bool
    let scrcpyAvailable: Bool
    let adbSerial: String
    let mirrorReady: Bool
}

struct ContinuityEventLogDTO: Identifiable, Codable {
    let id: Int64
    let tsMs: Int64
    let type: String
    let summary: String
}

struct SharedNoteDTO: Codable {
    let origin: String
    let text: String
    let tsMs: Int64
}

struct RecentPhotoDTO: Identifiable, Codable {
    var id: String { path }
    let path: String
    let name: String
    let size: Int64
    let mtimeMs: Int64
    let thumbBase64: String
}

struct MediaBridgeStateDTO: Codable {
    let s25CameraStreaming: Bool
    let s25MicStreaming: Bool
    let s25ScreenStreaming: Bool
    let facing: String?
    let torch: Bool?
    let zoom: Double?
}

struct DiscoveredPhoneDTO: Identifiable, Codable {
    var id: String { host }
    let host: String
    let port: Int
    let model: String
    let manufacturer: String
    let android: String
}

struct ContinuitySnapshotDTO: Codable {
    var clipboard: ClipboardItemDTO?
    var clipboardHistory: [ClipboardItemDTO]
    var notifications: [PhoneNotificationDTO]
    var mutedPackages: [String]
    var callState: CallStateDTO
    var mediaState: MediaStateDTO
    var lastHandoff: HandoffItemDTO?
    var lastCameraCapture: CameraCaptureDTO?
    var phoneTelemetry: PhoneTelemetryDTO?
    var mediaBridgeState: MediaBridgeStateDTO?
    var sharedNote: SharedNoteDTO?
    var recentEvents: [ContinuityEventLogDTO]?
    var settings: ContinuitySettingsDTO?
    var mirror: MirrorCapabilitiesDTO?
}

struct SmsThreadDTO: Identifiable, Codable {
    var id: Int64 { threadId }
    let threadId: Int64
    let address: String
    let displayName: String
    let snippet: String
    let dateMs: Int64
    let unreadCount: Int
}

struct SmsMessageDTO: Identifiable, Codable {
    let id: Int64
    let threadId: Int64
    let address: String
    let body: String
    let dateMs: Int64
    let type: Int
}

struct CallLogDTO: Identifiable, Codable {
    let id: Int64
    let number: String
    let name: String
    let type: String
    let dateMs: Int64
    let durationSec: Int64
}

struct ContactDTO: Identifiable, Codable {
    var id: String { "\(name)-\(number)" }
    let name: String
    let number: String
}

struct StatusResponseDTO: Codable {
    let config: AirBridgeConfigDTO
    let paused: Bool
    let phone: PhoneInfoDTO?
    let mac: MacInfoDTO?
    let mounted: Bool
    let syncing: Bool
    let lastSyncAt: String?
    let lastSyncSummary: String?
    let usedHuman: String
    let totalHuman: String
    let history: [TransferHistoryItem]
    let continuity: ContinuitySnapshotDTO?
    let mirror: MirrorCapabilitiesDTO?
}

struct FileEntryDTO: Identifiable, Codable {
    var id: String { path }
    let name: String
    let path: String
    let isDir: Bool
    let size: Int64
    let mtimeMs: Int64
}

struct DirListResponseDTO: Codable {
    let path: String
    let entries: [FileEntryDTO]
}

enum AirTab: String, CaseIterable {
    case overview = "Bridge"
    case continuity = "Continuity"
    case messagesCalls = "Messages & Calls"
    case files = "Dual Files"
    case sync = "Drives & Privacy"
}
