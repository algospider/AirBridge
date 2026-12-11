import AppKit
import Foundation

@MainActor
final class BridgeViewModel: ObservableObject {
    @Published var status: StatusResponseDTO?
    @Published var daemonAlive: Bool = false
    @Published var phonePath: String = ""
    @Published var macPath: String = ""
    @Published var phoneEntries: [FileEntryDTO] = []
    @Published var macEntries: [FileEntryDTO] = []
    @Published var phoneError: String?
    @Published var macError: String?
    @Published var busyMessage: String?
    @Published var selectedTab: AirTab = .overview
    @Published var sortBy: String = "name"
    @Published var showConnectSheet: Bool = false
    @Published var connectHostInput: String = ""
    @Published var connectTokenInput: String = ""
    @Published var connectFeedback: String?

    private let baseURL = URL(string: "http://127.0.0.1:8765")!
    private let session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.connectionProxyDictionary = [:]
        return URLSession(configuration: cfg)
    }()
    private var timer: Timer?
    private var childDaemon: Process?
    private var isShuttingDown = false

    private func cliExecutablePath() -> String {
        if let bundled = Bundle.main.resourceURL?.appendingPathComponent("bin/airbridge").path,
           FileManager.default.isExecutableFile(atPath: bundled) {
            return bundled
        }
        let symlink = "\(NSHomeDirectory())/.local/bin/airbridge"
        if FileManager.default.isExecutableFile(atPath: symlink) { return symlink }
        return "\(NSHomeDirectory())/AirBridge/bin/airbridge"
    }

    init() {
        startDaemonIfNeeded()
        refresh()
        timer = Timer.scheduledTimer(withTimeInterval: 3.5, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.refresh() }
        }
    }

    func startDaemonIfNeeded() {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/status"))
        req.timeoutInterval = 1.0
        session.dataTask(with: req) { [weak self] data, _, err in
            if err != nil || data == nil {
                Task { @MainActor in self?.launchDaemonProcess() }
            }
        }.resume()
    }

    private func launchDaemonProcess() {
        if let proc = childDaemon, proc.isRunning { return }
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        proc.arguments = ["python3", cliExecutablePath(), "daemon"]
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        try? proc.run()
        childDaemon = proc
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { [weak self] in
            self?.refresh()
            self?.loadDualFiles()
        }
    }

    func refresh() {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/status"))
        req.timeoutInterval = 2.5
        session.dataTask(with: req) { [weak self] data, _, _ in
            guard let self else { return }
            if let data, let decoded = try? JSONDecoder().decode(StatusResponseDTO.self, from: data) {
                Task { @MainActor in
                    self.daemonAlive = true
                    self.status = decoded
                    if self.connectHostInput.isEmpty { self.connectHostInput = decoded.config.host }
                }
            } else {
                Task { @MainActor in
                    self.daemonAlive = false
                    self.status = nil
                }
            }
        }.resume()
    }

    func togglePause() {
        guard let st = status else {
            launchDaemonProcess()
            return
        }
        post(path: st.paused ? "api/resume" : "api/pause") { [weak self] in self?.refresh() }
    }

    func syncNow() {
        busyMessage = "Syncing..."
        post(path: "api/sync") { [weak self] in
            self?.busyMessage = nil
            self?.refresh()
            self?.loadDualFiles()
        }
    }

    func toggleMount() {
        post(path: "api/mount-toggle") { [weak self] in self?.refresh() }
    }

    func connectPhone(host: String, token: String = "") {
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        let trimmedTok = token.trimmingCharacters(in: .whitespacesAndNewlines)
        connectFeedback = trimmedHost.isEmpty ? "Discovering phone on Wi-Fi..." : "Probing \(trimmedHost)..."
        var payload: [String: Any] = ["host": trimmedHost]
        if !trimmedTok.isEmpty {
            payload["token"] = trimmedTok
        }
        postJson(path: "api/connect", body: payload) { [weak self] data in
            guard let self else { return }
            if let data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                if obj["ok"] as? Bool == true {
                    self.connectFeedback = "Connected"
                    self.connectTokenInput = ""
                    self.showConnectSheet = false
                    self.refresh()
                    self.loadDualFiles()
                } else {
                    self.connectFeedback = (obj["error"] as? String) ?? "Phone unreachable"
                }
            } else {
                self.connectFeedback = "Daemon unavailable"
            }
        }
    }

    func setSkipNomedia(_ enabled: Bool) {
        postJson(path: "api/settings", body: ["skip_nomedia": enabled]) { [weak self] _ in self?.refresh() }
    }

    func setAutoMountFinder(_ enabled: Bool) {
        postJson(path: "api/settings", body: ["auto_mount_finder": enabled]) { [weak self] _ in self?.refresh() }
    }

    func setAutoSyncEnabled(_ enabled: Bool) {
        postJson(path: "api/settings", body: ["auto_sync_enabled": enabled]) { [weak self] _ in self?.refresh() }
    }

    func cleanupClutter() {
        post(path: "api/cleanup") { [weak self] in self?.refresh() }
    }

    func updateFolder(id: String, mode: String, enabled: Bool) {
        postJson(path: "api/folder", body: ["id": id, "mode": mode, "enabled": enabled]) { [weak self] _ in
            self?.refresh()
        }
    }

    func loadDualFiles() {
        loadPhoneDir(phonePath)
        loadMacDir(macPath)
    }

    func cycleSort() {
        switch sortBy {
        case "name": sortBy = "mtime"
        case "mtime": sortBy = "size"
        default: sortBy = "name"
        }
        loadDualFiles()
    }

    var sortLabel: String {
        switch sortBy {
        case "mtime": return "Newest"
        case "size": return "Largest"
        default: return "A-Z"
        }
    }

    func loadPhoneDir(_ rel: String) {
        phonePath = rel
        var comps = URLComponents(url: baseURL.appendingPathComponent("api/phone/ls"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [
            URLQueryItem(name: "path", value: rel),
            URLQueryItem(name: "sort", value: sortBy)
        ]
        session.dataTask(with: comps.url!) { [weak self] data, _, err in
            guard let self else { return }
            if let data, let decoded = try? JSONDecoder().decode(DirListResponseDTO.self, from: data) {
                Task { @MainActor in
                    self.phoneError = nil
                    self.phoneEntries = decoded.entries
                }
            } else {
                let msg = Self.extractError(from: data) ?? err?.localizedDescription ?? "Phone unreachable"
                Task { @MainActor in
                    self.phoneEntries = []
                    self.phoneError = msg
                }
            }
        }.resume()
    }

    func loadMacDir(_ rel: String) {
        macPath = rel
        var comps = URLComponents(url: baseURL.appendingPathComponent("api/mac/ls"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [
            URLQueryItem(name: "path", value: rel),
            URLQueryItem(name: "sort", value: sortBy)
        ]
        session.dataTask(with: comps.url!) { [weak self] data, _, err in
            guard let self else { return }
            if let data, let decoded = try? JSONDecoder().decode(DirListResponseDTO.self, from: data) {
                Task { @MainActor in
                    self.macError = nil
                    self.macEntries = decoded.entries
                }
            } else {
                let msg = Self.extractError(from: data) ?? err?.localizedDescription ?? "Mac directory error"
                Task { @MainActor in
                    self.macEntries = []
                    self.macError = msg
                }
            }
        }.resume()
    }

    func pullFromPhone(_ entry: FileEntryDTO) {
        guard !entry.isDir else { return }
        let destDir = macPath.isEmpty ? "\(NSHomeDirectory())/Downloads" : "\(NSHomeDirectory())/\(macPath)"
        busyMessage = "Copying \(entry.name)..."
        postJson(path: "api/phone/pull", body: ["remotePath": entry.path, "localDest": "\(destDir)/\(entry.name)"]) { [weak self] data in
            self?.finishTransfer(data: data)
        }
    }

    func pushToPhone(_ entry: FileEntryDTO) {
        guard !entry.isDir else { return }
        busyMessage = "Sending \(entry.name)..."
        postJson(path: "api/phone/push", body: ["localPath": "\(NSHomeDirectory())/\(entry.path)", "remoteDir": phonePath]) { [weak self] data in
            self?.finishTransfer(data: data)
        }
    }

    private func finishTransfer(data: Data?) {
        if let err = Self.extractError(from: data) {
            busyMessage = "Failed: \(err)"
            DispatchQueue.main.asyncAfter(deadline: .now() + 3.0) { [weak self] in
                if self?.busyMessage?.hasPrefix("Failed:") == true { self?.busyMessage = nil }
            }
        } else {
            busyMessage = nil
        }
        loadDualFiles()
        refresh()
    }

    nonisolated private static func extractError(from data: Data?) -> String? {
        guard let data,
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let err = obj["error"] as? String,
              !err.isEmpty else {
            return nil
        }
        return err
    }

    func openFinderPhone() {
        let p = status?.config.mount_point ?? "\(NSHomeDirectory())/Phone"
        NSWorkspace.shared.open(URL(fileURLWithPath: p))
    }

    func openFinderSync() {
        let p = status?.config.sync_root ?? "\(NSHomeDirectory())/PhoneSync"
        try? FileManager.default.createDirectory(atPath: p, withIntermediateDirectories: true)
        NSWorkspace.shared.open(URL(fileURLWithPath: p))
    }

    func shutdownAndQuit() {
        if isShuttingDown { return }
        isShuttingDown = true
        timer?.invalidate()
        let sem = DispatchSemaphore(value: 0)
        var req = URLRequest(url: baseURL.appendingPathComponent("api/shutdown"))
        req.httpMethod = "POST"
        req.timeoutInterval = 1.5
        session.dataTask(with: req) { _, _, _ in sem.signal() }.resume()
        _ = sem.wait(timeout: .now() + 1.5)

        if let proc = childDaemon, proc.isRunning { proc.terminate() }
        let stopProc = Process()
        stopProc.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        stopProc.arguments = ["python3", cliExecutablePath(), "stop"]
        try? stopProc.run()
        stopProc.waitUntilExit()
        NSApp.terminate(nil)
    }

    private func post(path: String, completion: @escaping () -> Void) {
        var req = URLRequest(url: baseURL.appendingPathComponent(path))
        req.httpMethod = "POST"
        req.timeoutInterval = 20.0
        session.dataTask(with: req) { _, _, _ in
            Task { @MainActor in completion() }
        }.resume()
    }

    private func postJson(path: String, body: [String: Any], completion: @escaping (Data?) -> Void) {
        var req = URLRequest(url: baseURL.appendingPathComponent(path))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)
        req.timeoutInterval = 30.0
        session.dataTask(with: req) { data, _, _ in
            Task { @MainActor in completion(data) }
        }.resume()
    }
}
