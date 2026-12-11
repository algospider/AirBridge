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
    let folders: [SyncFolderConfig]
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
    case files = "Dual Files"
    case sync = "Drives & Privacy"
}
