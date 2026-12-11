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
    @Published var busyMessage: String?
    @Published var selectedTab: AirTab = .overview
    @Published var sortBy: String = "name"
    @Published var showConnectSheet: Bool = false
    @Published var connectHostInput: String = ""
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

    func connectPhone(host: String) {
        connectFeedback = "Probing \(host)..."
        postJson(path: "api/connect", body: ["host": host]) { [weak self] data in
            guard let self else { return }
            if let data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               obj["ok"] as? Bool == true {
                self.connectFeedback = "Connected"
                self.showConnectSheet = false
                self.refresh()
                self.loadDualFiles()
            } else {
                self.connectFeedback = "Phone unreachable at \(host)"
            }
        }
    }

    func setSkipNomedia(_ enabled: Bool) {
        postJson(path: "api/settings", body: ["skip_nomedia": enabled]) { [weak self] _ in self?.refresh() }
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
        loadMacDir(macPath)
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
        comps.queryItems = [URLQueryItem(name: "path", value: rel)]
        session.dataTask(with: comps.url!) { [weak self] data, _, _ in
            guard let data, let decoded = try? JSONDecoder().decode(DirListResponseDTO.self, from: data) else { return }
            Task { @MainActor in self?.phoneEntries = decoded.entries }
        }.resume()
    }

    func loadMacDir(_ rel: String) {
        macPath = rel
        var comps = URLComponents(url: baseURL.appendingPathComponent("api/mac/ls"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [
            URLQueryItem(name: "path", value: rel),
            URLQueryItem(name: "sort", value: sortBy)
        ]
        session.dataTask(with: comps.url!) { [weak self] data, _, _ in
            guard let data, let decoded = try? JSONDecoder().decode(DirListResponseDTO.self, from: data) else { return }
            Task { @MainActor in self?.macEntries = decoded.entries }
        }.resume()
    }

    func pullFromPhone(_ entry: FileEntryDTO) {
        guard !entry.isDir else { return }
        let destDir = macPath.isEmpty ? "\(NSHomeDirectory())/Downloads" : "\(NSHomeDirectory())/\(macPath)"
        busyMessage = "Copying \(entry.name)..."
        postJson(path: "api/phone/pull", body: ["remotePath": entry.path, "localDest": "\(destDir)/\(entry.name)"]) { [weak self] _ in
            self?.busyMessage = nil
            self?.loadDualFiles()
            self?.refresh()
        }
    }

    func pushToPhone(_ entry: FileEntryDTO) {
        guard !entry.isDir else { return }
        busyMessage = "Sending \(entry.name)..."
        postJson(path: "api/phone/push", body: ["localPath": "\(NSHomeDirectory())/\(entry.path)", "remoteDir": phonePath]) { [weak self] _ in
            self?.busyMessage = nil
            self?.loadDualFiles()
            self?.refresh()
        }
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
