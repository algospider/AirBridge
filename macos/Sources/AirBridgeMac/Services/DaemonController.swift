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

    // Continuity live state
    @Published var continuity: ContinuitySnapshotDTO = ContinuitySnapshotDTO(
        clipboard: nil,
        clipboardHistory: [],
        notifications: [],
        mutedPackages: [],
        callState: CallStateDTO(state: "idle", number: "", displayName: "", tsMs: 0),
        mediaState: MediaStateDTO(isPlaying: false, title: "", artist: "", album: nil, packageName: nil, appName: nil, artBase64: nil, durationMs: nil, positionMs: nil),
        lastHandoff: nil,
        lastCameraCapture: nil,
        phoneTelemetry: nil,
        mediaBridgeState: nil,
        sharedNote: nil,
        recentEvents: [],
        settings: nil,
        mirror: nil
    )
    @Published var smsThreads: [SmsThreadDTO] = []
    @Published var smsMessages: [SmsMessageDTO] = []
    @Published var selectedThread: SmsThreadDTO?
    @Published var smsError: String?
    @Published var callLogs: [CallLogDTO] = []
    @Published var callsError: String?
    @Published var contacts: [ContactDTO] = []
    @Published var isRingingPhone: Bool = false
    @Published var mirrorFeedback: String?
    @Published var s25CameraRequested: Bool = false
    @Published var s25MicRequested: Bool = false
    @Published var s25CameraFacing: String = "back"
    @Published var s25Torch: Bool = false
    @Published var s25Zoom: Double = 1.0
    @Published var macMediaPerms: MacMediaPermissions = MacMediaPermissionHelper.current()
    @Published var obsCamState: ObsCamExtensionState = .extensionUnknown
    @Published var recentPhotos: [RecentPhotoDTO] = []
    @Published var photosLoading: Bool = false
    @Published var photosError: String?
    @Published var sharedNoteDraft: String = ""
    @Published var noteFeedback: String?
    private var lastAppliedNoteTs: Int64 = 0

    // View drafts persisted across tab switches (CommandLineTools SwiftUI macro-free pattern)
    @Published var declineSmsInput: String = "Can I call you back shortly?"
    @Published var handoffInput: String = ""
    @Published var replyDrafts: [String: String] = [:]
    @Published var isDropTargeted: Bool = false
    @Published var messagesSubTab: Int = 0
    @Published var composerText: String = ""
    @Published var newNumberInput: String = ""
    @Published var contactSearch: String = ""
    @Published var showNewSmsSheet: Bool = false
    @Published var discoveredPhones: [DiscoveredPhoneDTO] = []
    @Published var discoveringPhones: Bool = false
    @Published var wirelessPairCode: String?
    @Published var wirelessPairHost: String?
    @Published var wirelessPairRequestId: String?
    @Published var obsVirtualCamRunning: Bool = false

    private let baseURL = URL(string: "http://127.0.0.1:8765")!
    private let session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.connectionProxyDictionary = [:]
        return URLSession(configuration: cfg)
    }()
    private var timer: Timer?
    private var pairPollTimer: Timer?
    private var childDaemon: Process?
    @Published var isShuttingDown: Bool = false
    private(set) var teardownCompleted: Bool = false
    private var shutdownCompletions: [() -> Void] = []
    private var sseTask: Task<Void, Never>?
    private var deliveredNotifKeys = Set<String>()
    private var deliveredNotifFingerprints: [String: (String, Date)] = [:]

    let clipboardMonitor = MacClipboardMonitor()
    let notificationBridge = MacNotificationBridge()
    let mediaHost = MacMediaHostServer(port: 8789)
    let phoneMedia = PhoneMediaClient()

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
        notificationBridge.setup(
            onReply: { [weak self] key, idx, text in
                self?.replyToNotification(key: key, actionIndex: idx, replyText: text)
            },
            onDismiss: { [weak self] key in
                self?.dismissNotification(key: key)
            },
            onOpenUrl: { urlStr in
                if let u = URL(string: urlStr) { NSWorkspace.shared.open(u) }
            }
        )
        clipboardMonitor.start { [weak self] kind, text, imgB64, mime in
            self?.pushMacClipboard(kind: kind, text: text, imageBase64: imgB64, mime: mime)
        }
        mediaHost.onLoopbackCameraRequested = { [weak self] in
            Task { @MainActor in
                guard let self, !self.isShuttingDown, self.status?.paused != true else { return }
                if !self.s25CameraRequested {
                    self.s25CameraRequested = true
                    self.syncS25MediaStreams()
                }
                if !self.phoneMedia.phoneCameraActive {
                    self.phoneMedia.startPhoneCameraStream()
                }
            }
        }
        phoneMedia.onCameraFrame = { [weak mediaHost] jpg in
            mediaHost?.publishPhoneCameraFrame(jpg)
        }
        mediaHost.start()
        phoneMedia.refreshAudioDevices()
        obsVirtualCamRunning = ObsAndAudioBridge.isAirBridgeObsRunning()
        startDaemonIfNeeded()
        refresh()
        startContinuityStream()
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

    nonisolated private static func pythonCliProcess(cliPath: String, command: String) -> Process {
        let proc = Process()
        let candidates = ["/opt/homebrew/bin/python3", "/usr/local/bin/python3"]
        if let py = candidates.first(where: { FileManager.default.isExecutableFile(atPath: $0) }) {
            proc.executableURL = URL(fileURLWithPath: py)
            proc.arguments = [cliPath, command]
        } else {
            proc.executableURL = URL(fileURLWithPath: "/usr/bin/env")
            proc.arguments = ["python3", cliPath, command]
        }
        return proc
    }

    private func launchDaemonProcess() {
        if let proc = childDaemon, proc.isRunning { return }
        let proc = Self.pythonCliProcess(cliPath: cliExecutablePath(), command: "daemon")
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        try? proc.run()
        childDaemon = proc
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { [weak self] in
            self?.refresh()
            self?.loadDualFiles()
            self?.refreshContinuityState()
        }
    }

    func refresh() {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/status"))
        req.timeoutInterval = 4.0
        session.dataTask(with: req) { [weak self] data, _, _ in
            guard let self else { return }
            if let data, let decoded = try? JSONDecoder().decode(StatusResponseDTO.self, from: data) {
                Task { @MainActor in
                    self.daemonAlive = true
                    self.status = decoded
                    if self.connectHostInput.isEmpty { self.connectHostInput = decoded.config.host }
                    if let snap = decoded.continuity {
                        self.applySnapshot(snap)
                    }
                }
            } else {
                Task { @MainActor in
                    self.daemonAlive = false
                    self.status = nil
                }
            }
        }.resume()
    }

    func refreshContinuityState() {
        var req = URLRequest(url: baseURL.appendingPathComponent("api/continuity/state"))
        req.timeoutInterval = 3.0
        session.dataTask(with: req) { [weak self] data, _, _ in
            guard let self, let data,
                  let snap = try? JSONDecoder().decode(ContinuitySnapshotDTO.self, from: data) else { return }
            Task { @MainActor in self.applySnapshot(snap) }
        }.resume()
    }

    private func applySnapshot(_ snap: ContinuitySnapshotDTO) {
        self.continuity = snap
        if let clip = snap.clipboard,
           clip.origin != "mac",
           status?.config.continuity?.clipboard_sync ?? true {
            clipboardMonitor.applyRemote(clip)
        }
        if let note = snap.sharedNote,
           note.tsMs > lastAppliedNoteTs,
           note.origin != "mac" || sharedNoteDraft.isEmpty {
            sharedNoteDraft = note.text
            lastAppliedNoteTs = note.tsMs
        }
    }

    private func startContinuityStream() {
        sseTask?.cancel()
        sseTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                do {
                    var req = URLRequest(url: self.baseURL.appendingPathComponent("api/continuity/stream"))
                    req.timeoutInterval = 300
                    let (bytes, _) = try await self.session.bytes(for: req)
                    for try await line in bytes.lines {
                        if Task.isCancelled { break }
                        guard line.hasPrefix("data: ") else { continue }
                        let jsonStr = String(line.dropFirst(6))
                        if let data = jsonStr.data(using: .utf8) {
                            await MainActor.run { self.handleSseMessage(data) }
                        }
                    }
                } catch {
                    try? await Task.sleep(nanoseconds: 2_000_000_000)
                }
            }
        }
    }

    private func handleSseMessage(_ data: Data) {
        guard let rawObj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = rawObj["type"] as? String else { return }

        switch type {
        case "snapshot":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let snap = try? JSONDecoder().decode(ContinuitySnapshotDTO.self, from: pd) {
                applySnapshot(snap)
            }
        case "clipboard":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let clip = try? JSONDecoder().decode(ClipboardItemDTO.self, from: pd) {
                continuity.clipboard = clip
                continuity.clipboardHistory = ([clip] + continuity.clipboardHistory.filter { $0.hash != clip.hash }).prefix(20).map { $0 }
                if clip.origin != "mac", status?.config.continuity?.clipboard_sync ?? true {
                    clipboardMonitor.applyRemote(clip)
                }
            }
        case "notification":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let notif = try? JSONDecoder().decode(PhoneNotificationDTO.self, from: pd) {
                continuity.notifications.removeAll { $0.key == notif.key }
                continuity.notifications.insert(notif, at: 0)
                let fp = "\(notif.title)\0\(notif.text)\0\(notif.bigText ?? "")"
                let now = Date()
                let prev = deliveredNotifFingerprints[notif.key]
                let unchangedRecent = prev.map { $0.0 == fp && now.timeIntervalSince($0.1) < 12.0 } ?? false
                if !deliveredNotifKeys.contains(notif.key) && !unchangedRecent {
                    deliveredNotifKeys.insert(notif.key)
                    deliveredNotifFingerprints[notif.key] = (fp, now)
                    notificationBridge.deliverPhoneNotification(notif)
                }
            }
        case "notification_snapshot":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let list = try? JSONDecoder().decode([PhoneNotificationDTO].self, from: pd) {
                continuity.notifications = list
            }
        case "notification_dismissed":
            if let p = rawObj["payload"] as? [String: Any], let key = p["key"] as? String {
                continuity.notifications.removeAll { $0.key == key }
                deliveredNotifKeys.remove(key)
                deliveredNotifFingerprints.removeValue(forKey: key)
                notificationBridge.removeNotification(key: key)
            }
        case "call_state":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let cs = try? JSONDecoder().decode(CallStateDTO.self, from: pd) {
                continuity.callState = cs
                if cs.state == "ringing" {
                    MacSoundHelper.playPing()
                    let who = cs.displayName.isEmpty ? cs.number : cs.displayName
                    notificationBridge.deliverBanner(
                        id: "call_\(cs.tsMs)",
                        title: "Incoming Call on Galaxy S25",
                        subtitle: who.isEmpty ? "Unknown Caller" : who,
                        body: "Answer or decline directly in AirBridge"
                    )
                }
            }
        case "media_state":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let ms = try? JSONDecoder().decode(MediaStateDTO.self, from: pd) {
                continuity.mediaState = ms
            }
        case "sms_received":
            if let p = rawObj["payload"] as? [String: Any] {
                let typeVal = p["type"] as? Int ?? 1
                if typeVal == 1 {
                    let who = (p["displayName"] as? String)?.isEmpty == false ? (p["displayName"] as! String) : (p["address"] as? String ?? "SMS")
                    let body = p["body"] as? String ?? ""
                    notificationBridge.deliverBanner(id: "sms_\(p["dateMs"] ?? Date().timeIntervalSince1970)", title: "Message · \(who)", subtitle: "Galaxy S25 SMS", body: body)
                }
                if selectedTab == .messagesCalls {
                    loadSmsThreads()
                    if let cur = selectedThread { loadSmsMessages(thread: cur) }
                }
            }
        case "handoff":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let h = try? JSONDecoder().decode(HandoffItemDTO.self, from: pd) {
                continuity.lastHandoff = h
                if h.origin != "mac" {
                    if let url = h.url, !url.isEmpty {
                        if status?.config.continuity?.handoff_auto_open == true, let u = URL(string: url) {
                            NSWorkspace.shared.open(u)
                        } else {
                            notificationBridge.deliverBanner(
                                id: "handoff_\(h.tsMs)",
                                title: "Handoff from Galaxy S25",
                                subtitle: h.title ?? "Click to open on Mac",
                                body: url,
                                openUrl: url
                            )
                        }
                    } else if let fp = h.filePath, !fp.isEmpty {
                        notificationBridge.deliverBanner(
                            id: "airdrop_\(h.tsMs)",
                            title: "AirDrop from Galaxy S25",
                            subtitle: h.title ?? "Saved to ~/Downloads/AirBridgeDrop",
                            body: fp
                        )
                    }
                }
            }
        case "camera_capture":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let cap = try? JSONDecoder().decode(CameraCaptureDTO.self, from: pd) {
                continuity.lastCameraCapture = cap
                if let b64 = cap.imageBase64, let raw = Data(base64Encoded: b64) {
                    let hash = MacClipboardMonitor.sha256(prefix: "image:", data: raw)
                    clipboardMonitor.applyLocalImageData(raw, hash: hash)
                }
                busyMessage = "S25 \(cap.mode) saved & copied to clipboard"
                notificationBridge.deliverBanner(
                    id: "cam_\(cap.tsMs)",
                    title: "Continuity Camera",
                    subtitle: "Copied to Clipboard & saved to Desktop",
                    body: (cap.localPath as NSString).lastPathComponent
                )
                DispatchQueue.main.asyncAfter(deadline: .now() + 3.5) { [weak self] in
                    if self?.busyMessage?.contains("copied to clipboard") == true { self?.busyMessage = nil }
                }
            }
        case "ping_mac":
            MacSoundHelper.playPing()
            notificationBridge.deliverBanner(
                id: "ping_\(Date().timeIntervalSince1970)",
                title: "Find My Mac",
                subtitle: "Ping from Galaxy S25",
                body: "Your phone triggered a Find Mac chime."
            )
        case "phone_telemetry":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let tel = try? JSONDecoder().decode(PhoneTelemetryDTO.self, from: pd) {
                continuity.phoneTelemetry = tel
            }
        case "media_bridge":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let mb = try? JSONDecoder().decode(MediaBridgeStateDTO.self, from: pd) {
                continuity.mediaBridgeState = mb
                if mb.s25CameraStreaming && s25CameraRequested && !phoneMedia.phoneCameraActive {
                    phoneMedia.startPhoneCameraStream()
                }
                if mb.s25MicStreaming && s25MicRequested && !phoneMedia.phoneMicActive {
                    phoneMedia.startPhoneMicStream()
                }
                if mb.s25ScreenStreaming && S25MirrorWindowController.shared.isOpen {
                    S25MirrorWindowController.shared.vm.nudgeConnect()
                }
            }
        case "note":
            if let p = rawObj["payload"],
               let pd = try? JSONSerialization.data(withJSONObject: p),
               let note = try? JSONDecoder().decode(SharedNoteDTO.self, from: pd) {
                continuity.sharedNote = note
                if note.tsMs > lastAppliedNoteTs && (note.origin != "mac" || sharedNoteDraft.isEmpty) {
                    sharedNoteDraft = note.text
                    lastAppliedNoteTs = note.tsMs
                }
            }
        case "battery_alert":
            if let p = rawObj["payload"] as? [String: Any],
               let kind = p["kind"] as? String {
                let level = p["level"] as? Int ?? 0
                let title = kind == "full" ? "Galaxy S25 Fully Charged" : "Galaxy S25 Battery Low"
                let body = kind == "full"
                    ? "Battery reached \(level)% — safe to unplug."
                    : "Battery is at \(level)%."
                notificationBridge.deliverBanner(
                    id: "batt_\(kind)_\(level)",
                    title: title,
                    subtitle: "AirBridge Telemetry",
                    body: body
                )
            }
        default:
            break
        }
    }

    // --- Continuity Actions ---
    func pushMacClipboard(kind: String, text: String, imageBase64: String, mime: String) {
        guard status?.config.continuity?.clipboard_sync ?? true else { return }
        postJson(path: "api/continuity/clipboard/push", body: [
            "origin": "mac",
            "kind": kind,
            "text": text,
            "imageBase64": imageBase64,
            "mime": mime,
            "tsMs": Int64(Date().timeIntervalSince1970 * 1000)
        ]) { [weak self] _ in
            self?.refreshContinuityState()
        }
    }

    func sendCurrentMacClipboardNow() {
        let pb = NSPasteboard.general
        if let str = pb.string(forType: .string), !str.isEmpty {
            pushMacClipboard(kind: "text", text: str, imageBase64: "", mime: "text/plain")
            busyMessage = "Clipboard sent to Galaxy S25"
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { [weak self] in
                if self?.busyMessage == "Clipboard sent to Galaxy S25" { self?.busyMessage = nil }
            }
        }
    }

    func copyClipboardItemToMac(_ item: ClipboardItemDTO) {
        clipboardMonitor.applyRemote(item)
        busyMessage = "Copied to Mac clipboard"
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.0) { [weak self] in
            if self?.busyMessage == "Copied to Mac clipboard" { self?.busyMessage = nil }
        }
    }

    func replyToNotification(key: String, actionIndex: Int, replyText: String?) {
        var payload: [String: Any] = ["key": key, "actionIndex": actionIndex]
        if let replyText { payload["replyText"] = replyText }
        postJson(path: "api/continuity/notifications/action", body: payload) { [weak self] _ in
            self?.refreshContinuityState()
        }
    }

    func dismissNotification(key: String) {
        continuity.notifications.removeAll { $0.key == key }
        notificationBridge.removeNotification(key: key)
        postJson(path: "api/continuity/notifications/dismiss", body: ["key": key]) { _ in }
    }

    func toggleMutePackage(_ pkg: String, muted: Bool) {
        postJson(path: "api/continuity/notifications/mute", body: ["pkg": pkg, "muted": muted]) { [weak self] _ in
            self?.refreshContinuityState()
        }
    }

    func loadSmsThreads() {
        session.dataTask(with: baseURL.appendingPathComponent("api/continuity/sms/threads")) { [weak self] data, _, err in
            guard let self else { return }
            if let data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let arr = obj["threads"],
               let td = try? JSONSerialization.data(withJSONObject: arr),
               let decoded = try? JSONDecoder().decode([SmsThreadDTO].self, from: td) {
                let errMsg = (obj["ok"] as? Bool == false) ? (obj["error"] as? String) : nil
                Task { @MainActor in
                    self.smsError = errMsg
                    self.smsThreads = decoded
                    if self.selectedThread == nil, let first = decoded.first {
                        self.loadSmsMessages(thread: first)
                    }
                }
            } else {
                let msg = Self.extractError(from: data) ?? err?.localizedDescription ?? "Unable to load messages"
                Task { @MainActor in self.smsError = msg }
            }
        }.resume()
    }

    func loadSmsMessages(thread: SmsThreadDTO) {
        selectedThread = thread
        var comps = URLComponents(url: baseURL.appendingPathComponent("api/continuity/sms/messages"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "threadId", value: "\(thread.threadId)")]
        session.dataTask(with: comps.url!) { [weak self] data, _, _ in
            guard let self, let data,
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let arr = obj["messages"],
                  let md = try? JSONSerialization.data(withJSONObject: arr),
                  let decoded = try? JSONDecoder().decode([SmsMessageDTO].self, from: md) else { return }
            Task { @MainActor in self.smsMessages = decoded }
        }.resume()
    }

    func sendSms(address: String, body: String, completion: (() -> Void)? = nil) {
        postJson(path: "api/continuity/sms/send", body: ["address": address, "body": body]) { [weak self] data in
            if let err = Self.extractError(from: data) {
                self?.smsError = err
            } else {
                self?.loadSmsThreads()
                if let cur = self?.selectedThread { self?.loadSmsMessages(thread: cur) }
                completion?()
            }
        }
    }

    func loadCallsAndContacts(contactQuery: String = "") {
        session.dataTask(with: baseURL.appendingPathComponent("api/continuity/calls/log")) { [weak self] data, _, err in
            guard let self else { return }
            if let data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let arr = obj["calls"],
               let cd = try? JSONSerialization.data(withJSONObject: arr),
               let decoded = try? JSONDecoder().decode([CallLogDTO].self, from: cd) {
                let errMsg = (obj["ok"] as? Bool == false) ? (obj["error"] as? String) : nil
                Task { @MainActor in
                    self.callsError = errMsg
                    self.callLogs = decoded
                }
            } else {
                let msg = Self.extractError(from: data) ?? err?.localizedDescription ?? "Call log unavailable"
                Task { @MainActor in self.callsError = msg }
            }
        }.resume()

        var comps = URLComponents(url: baseURL.appendingPathComponent("api/continuity/contacts"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "q", value: contactQuery)]
        session.dataTask(with: comps.url!) { [weak self] data, _, _ in
            guard let self, let data,
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let arr = obj["contacts"],
                  let cd = try? JSONSerialization.data(withJSONObject: arr),
                  let decoded = try? JSONDecoder().decode([ContactDTO].self, from: cd) else { return }
            Task { @MainActor in self.contacts = decoded }
        }.resume()
    }

    func callAction(_ action: String, number: String = "", message: String = "") {
        postJson(path: "api/continuity/calls/action", body: ["action": action, "number": number, "message": message]) { [weak self] data in
            if let err = Self.extractError(from: data) {
                self?.callsError = err
            }
            self?.refreshContinuityState()
        }
    }

    func mediaControl(_ command: String) {
        postJson(path: "api/continuity/media/control", body: ["command": command]) { _ in }
    }

    func toggleRingPhone() {
        let next = !isRingingPhone
        isRingingPhone = next
        postJson(path: "api/continuity/ring", body: ["active": next]) { [weak self] _ in
            if !next { self?.isRingingPhone = false }
        }
    }

    func sendHandoff(url: String, text: String = "", title: String = "From Mac") {
        postJson(path: "api/continuity/handoff", body: ["url": url, "text": text, "title": title]) { [weak self] _ in
            self?.busyMessage = "Handed off to Galaxy S25"
            self?.refreshContinuityState()
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { [weak self] in
                if self?.busyMessage == "Handed off to Galaxy S25" { self?.busyMessage = nil }
            }
        }
    }

    func handoffActiveBrowserTab() {
        if let tab = MacBrowserTabHelper.activeBrowserTabUrl() {
            sendHandoff(url: tab.url, title: tab.title.isEmpty ? "Mac Browser Tab" : tab.title)
        } else if let str = NSPasteboard.general.string(forType: .string),
                  str.hasPrefix("http://") || str.hasPrefix("https://") {
            sendHandoff(url: str, title: "Clipboard Link from Mac")
        } else {
            busyMessage = "Copy a URL or focus Safari/Chrome/Arc first"
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.8) { [weak self] in
                if self?.busyMessage?.contains("Copy a URL") == true { self?.busyMessage = nil }
            }
        }
    }

    func captureFromPhone(mode: String) {
        busyMessage = "Opening camera on Galaxy S25..."
        postJson(path: "api/continuity/camera/capture", body: ["mode": mode]) { [weak self] data in
            if let err = Self.extractError(from: data) {
                self?.busyMessage = "Camera failed: \(err)"
            }
        }
    }

    func openWirelessMirror() {
        mirrorFeedback = nil
        S25MirrorWindowController.shared.openWindow(deviceName: status?.config.device_name ?? "Galaxy S25")
    }

    func launchMirror(mode: String = "display", facing: String = "back", turnScreenOff: Bool = false) {
        if mode == "display" && !turnScreenOff {
            openWirelessMirror()
            return
        }
        mirrorFeedback = "Launching \(mode == "camera" ? "Continuity Camera" : "Galaxy S25 Mirror")..."
        postJson(path: "api/continuity/mirror/launch", body: [
            "mode": mode,
            "facing": facing,
            "turnScreenOff": turnScreenOff,
            "audio": true
        ]) { [weak self] data in
            if let err = Self.extractError(from: data) {
                self?.mirrorFeedback = err
            } else {
                self?.mirrorFeedback = nil
            }
        }
    }

    func refreshMacMediaPerms() {
        macMediaPerms = MacMediaPermissionHelper.current()
        phoneMedia.refreshAudioDevices()
        obsCamState = ObsAndAudioBridge.obsExtensionStatus()
        obsVirtualCamRunning = ObsAndAudioBridge.isAirBridgeObsRunning()
    }

    func toggleS25Camera() {
        s25CameraRequested.toggle()
        syncS25MediaStreams()
        if s25CameraRequested {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { [weak self] in
                self?.phoneMedia.startPhoneCameraStream()
            }
        } else {
            phoneMedia.stopPhoneCameraStream()
        }
    }

    func flipS25Camera() {
        s25CameraFacing = (s25CameraFacing == "back") ? "front" : "back"
        if s25CameraFacing == "front" { s25Torch = false }
        s25CameraRequested = true
        syncS25MediaStreams()
        if !phoneMedia.phoneCameraActive {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { [weak self] in
                self?.phoneMedia.startPhoneCameraStream()
            }
        }
    }

    func toggleS25Torch() {
        s25Torch.toggle()
        if s25CameraRequested { syncS25MediaStreams() }
    }

    func setS25Zoom(_ zoom: Double) {
        s25Zoom = max(1.0, min(4.0, zoom))
        if s25CameraRequested { syncS25MediaStreams() }
    }

    func toggleS25Mic() {
        s25MicRequested.toggle()
        syncS25MediaStreams()
        if s25MicRequested {
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.7) { [weak self] in
                self?.phoneMedia.startPhoneMicStream()
            }
        } else {
            phoneMedia.stopPhoneMicStream()
        }
    }

    private func syncS25MediaStreams() {
        postJson(path: "api/continuity/s25-media", body: [
            "camera": s25CameraRequested,
            "mic": s25MicRequested,
            "facing": s25CameraFacing,
            "torch": s25Torch,
            "zoom": s25Zoom
        ]) { [weak self] data in
            if let data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               obj["needsApproval"] as? Bool == true {
                self?.mirrorFeedback = "Tap Allow on your Galaxy S25 screen to start camera/mic stream"
            } else if let err = Self.extractError(from: data) {
                self?.mirrorFeedback = err
            } else {
                self?.mirrorFeedback = nil
            }
        }
    }

    func toggleObsExternalCam() {
        if obsVirtualCamRunning || ObsAndAudioBridge.isAirBridgeObsRunning() {
            ObsAndAudioBridge.stopAirBridgeObs()
            obsVirtualCamRunning = false
            mirrorFeedback = "Stopped External Virtual Camera"
            obsCamState = ObsAndAudioBridge.obsExtensionStatus()
        } else {
            launchObsExternalCam()
        }
    }

    func launchObsExternalCam() {
        if !s25CameraRequested {
            s25CameraRequested = true
            syncS25MediaStreams()
        }
        if !phoneMedia.phoneCameraActive {
            phoneMedia.startPhoneCameraStream()
        }
        let res = ObsAndAudioBridge.launchObsVirtualCam()
        obsVirtualCamRunning = res.ok
        mirrorFeedback = res.message
        obsCamState = ObsAndAudioBridge.obsExtensionStatus()
    }

    func routeS25MicToVirtualBus() {
        phoneMedia.refreshAudioDevices()
        if let bus = ObsAndAudioBridge.findVirtualMicBus(in: phoneMedia.outputDevices) {
            phoneMedia.selectedOutputDeviceId = bus.id
            if !s25MicRequested {
                toggleS25Mic()
            } else {
                phoneMedia.startPhoneMicStream()
            }
            phoneMedia.mediaStatusMessage = "Routing S25 Mic -> \(bus.name) (pick as Mic Input in Meet/Zoom)"
        } else {
            ObsAndAudioBridge.openBlackHoleInstallerInTerminal()
            phoneMedia.mediaStatusMessage = "Opened Terminal to install BlackHole 2ch virtual audio bus"
        }
    }

    func saveSharedNote() {
        let ts = Int64(Date().timeIntervalSince1970 * 1000)
        lastAppliedNoteTs = ts
        postJson(path: "api/continuity/note", body: [
            "origin": "mac",
            "text": sharedNoteDraft,
            "tsMs": ts
        ]) { [weak self] data in
            guard let self else { return }
            if let err = Self.extractError(from: data) {
                self.noteFeedback = err
            } else {
                if let data,
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                   let noteObj = obj["note"],
                   let nd = try? JSONSerialization.data(withJSONObject: noteObj),
                   let saved = try? JSONDecoder().decode(SharedNoteDTO.self, from: nd) {
                    self.continuity.sharedNote = saved
                    self.lastAppliedNoteTs = saved.tsMs
                }
                self.noteFeedback = "Synced to Galaxy S25"
                DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { [weak self] in
                    if self?.noteFeedback == "Synced to Galaxy S25" { self?.noteFeedback = nil }
                }
            }
        }
    }

    func loadRecentPhotos(limit: Int = 24) {
        photosLoading = true
        photosError = nil
        var comps = URLComponents(url: baseURL.appendingPathComponent("api/continuity/photos/recent"), resolvingAgainstBaseURL: false)!
        comps.queryItems = [URLQueryItem(name: "limit", value: "\(limit)")]
        var req = URLRequest(url: comps.url!)
        req.timeoutInterval = 15.0
        session.dataTask(with: req) { [weak self] data, _, err in
            guard let self else { return }
            Task { @MainActor in
                self.photosLoading = false
                if let data,
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                   let arr = obj["photos"],
                   let pd = try? JSONSerialization.data(withJSONObject: arr),
                   let decoded = try? JSONDecoder().decode([RecentPhotoDTO].self, from: pd) {
                    self.recentPhotos = decoded
                    self.photosError = (obj["ok"] as? Bool == false) ? (obj["error"] as? String) : nil
                } else {
                    self.photosError = Self.extractError(from: data) ?? err?.localizedDescription ?? "Unable to load S25 photos"
                }
            }
        }.resume()
    }

    func copyPhotoToClipboard(_ photo: RecentPhotoDTO) {
        busyMessage = "Copying \(photo.name)..."
        postJson(path: "api/continuity/photos/save", body: ["remotePath": photo.path, "action": "clipboard"]) { [weak self] data in
            guard let self else { return }
            if let data,
               let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               let b64 = obj["imageBase64"] as? String,
               let raw = Data(base64Encoded: b64) {
                let hash = MacClipboardMonitor.sha256(prefix: "image:", data: raw)
                self.clipboardMonitor.applyLocalImageData(raw, hash: hash)
                self.busyMessage = "Copied \(photo.name) to Mac clipboard"
            } else {
                self.busyMessage = Self.extractError(from: data) ?? "Failed copying photo"
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.8) { [weak self] in
                if self?.busyMessage?.contains(photo.name) == true { self?.busyMessage = nil }
            }
        }
    }

    func savePhotoToDesktop(_ photo: RecentPhotoDTO) {
        busyMessage = "Saving \(photo.name)..."
        postJson(path: "api/continuity/photos/save", body: ["remotePath": photo.path, "action": "desktop"]) { [weak self] data in
            guard let self else { return }
            if let err = Self.extractError(from: data) {
                self.busyMessage = "Failed: \(err)"
            } else {
                self.busyMessage = "Saved \(photo.name) to Desktop"
            }
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.8) { [weak self] in
                if self?.busyMessage?.contains(photo.name) == true { self?.busyMessage = nil }
            }
        }
    }

    func copyObsVirtualFeedUrl() {
        let url = "http://127.0.0.1:8789/phone-cam.mjpg"
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(url, forType: .string)
        busyMessage = "Copied OBS / Virtual Feed URL: \(url)"
        DispatchQueue.main.asyncAfter(deadline: .now() + 3.0) { [weak self] in
            if self?.busyMessage?.contains("phone-cam.mjpg") == true { self?.busyMessage = nil }
        }
    }

    func togglePhoneDnd(_ enabled: Bool) {
        postJson(path: "api/continuity/dnd", body: ["enabled": enabled]) { [weak self] data in
            if let err = Self.extractError(from: data) {
                self?.busyMessage = err
            }
        }
    }

    func updateContinuitySetting(_ key: String, value: Bool) {
        postJson(path: "api/continuity/settings", body: [key: value]) { [weak self] _ in
            self?.refresh()
            self?.refreshContinuityState()
        }
    }

    func uploadDroppedUrls(_ urls: [URL]) {
        guard !urls.isEmpty else { return }
        busyMessage = "AirDropping \(urls.count) file(s) to Galaxy S25..."
        let group = DispatchGroup()
        var failures = 0
        for u in urls where u.isFileURL {
            group.enter()
            postJson(path: "api/phone/push", body: ["localPath": u.path, "remoteDir": "AirBridgeDrop"]) { data in
                if Self.extractError(from: data) != nil { failures += 1 }
                group.leave()
            }
        }
        group.notify(queue: .main) { [weak self] in
            self?.busyMessage = failures == 0 ? "AirDropped to S25 (/AirBridgeDrop)" : "AirDrop finished with \(failures) error(s)"
            self?.loadDualFiles()
            self?.refresh()
            DispatchQueue.main.asyncAfter(deadline: .now() + 3.0) { [weak self] in
                self?.busyMessage = nil
            }
        }
    }

    private func stopAllLocalServicesForIdleOrExit() {
        cancelWirelessPair()
        clipboardMonitor.stop()
        phoneMedia.stopPhoneCameraStream()
        phoneMedia.stopPhoneMicStream()
        S25MirrorWindowController.shared.close()
        ObsAndAudioBridge.stopAirBridgeObs()
        obsVirtualCamRunning = false
        s25CameraRequested = false
        s25MicRequested = false
        s25Torch = false
        isRingingPhone = false
        mediaHost.stop()
    }

    // --- Existing Bridge Methods ---
    func togglePause() {
        guard let st = status else {
            launchDaemonProcess()
            return
        }
        if st.paused {
            busyMessage = "Starting Bridge..."
            mediaHost.start()
            clipboardMonitor.start { [weak self] kind, text, imgB64, mime in
                self?.pushMacClipboard(kind: kind, text: text, imageBase64: imgB64, mime: mime)
            }
            post(path: "api/resume") { [weak self] in
                self?.busyMessage = nil
                self?.refresh()
                self?.refreshContinuityState()
            }
        } else {
            busyMessage = "Stopping Bridge..."
            stopAllLocalServicesForIdleOrExit()
            post(path: "api/pause") { [weak self] in
                self?.busyMessage = "Bridge stopped (0% background activity)"
                self?.refresh()
                DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) { [weak self] in
                    if self?.busyMessage?.contains("Bridge stopped") == true { self?.busyMessage = nil }
                }
            }
        }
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
                    self.refreshContinuityState()
                } else {
                    self.connectFeedback = (obj["error"] as? String) ?? "Phone unreachable"
                }
            } else {
                self.connectFeedback = "Daemon unavailable"
            }
        }
    }

    func discoverPhonesOnWifi() {
        discoveringPhones = true
        connectFeedback = "Scanning Wi-Fi for Galaxy S25..."
        var req = URLRequest(url: baseURL.appendingPathComponent("api/discover"))
        req.timeoutInterval = 8.0
        session.dataTask(with: req) { [weak self] data, _, err in
            guard let self else { return }
            Task { @MainActor in
                self.discoveringPhones = false
                if let data,
                   let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                   let arr = obj["phones"],
                   let pd = try? JSONSerialization.data(withJSONObject: arr),
                   let phones = try? JSONDecoder().decode([DiscoveredPhoneDTO].self, from: pd) {
                    self.discoveredPhones = phones
                    if let first = phones.first, self.connectHostInput.trimmingCharacters(in: .whitespaces).isEmpty {
                        self.connectHostInput = first.host
                    }
                    self.connectFeedback = phones.isEmpty
                        ? "No phone found yet — open AirBridge on Galaxy S25 on the same Wi-Fi"
                        : "Found \(phones.count) device(s) on Wi-Fi — click Pair Wirelessly"
                } else {
                    self.connectFeedback = err?.localizedDescription ?? "Discovery failed"
                }
            }
        }.resume()
    }

    func startWirelessPair(host: String) {
        cancelWirelessPair()
        let trimmedHost = host.trimmingCharacters(in: .whitespacesAndNewlines)
        connectFeedback = "Sending 1-tap pair request to phone..."
        var body: [String: Any] = ["macName": Host.current().localizedName ?? "Mac"]
        if !trimmedHost.isEmpty { body["host"] = trimmedHost }
        postJson(path: "api/pair/start", body: body) { [weak self] data in
            guard let self else { return }
            guard let data,
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
                self.connectFeedback = "Daemon unavailable"
                return
            }
            guard obj["ok"] as? Bool == true,
                  let reqId = obj["requestId"] as? String,
                  let pairHost = obj["host"] as? String,
                  let code = obj["code"] as? String else {
                self.connectFeedback = (obj["error"] as? String) ?? "Phone did not accept pair request"
                return
            }
            self.wirelessPairRequestId = reqId
            self.wirelessPairHost = pairHost
            self.wirelessPairCode = code
            self.connectHostInput = pairHost
            self.connectFeedback = "Approve pairing on your Galaxy S25 (Code: \(code))"
            self.pairPollTimer = Timer.scheduledTimer(withTimeInterval: 1.2, repeats: true) { [weak self] _ in
                Task { @MainActor in self?.pollWirelessPair() }
            }
        }
    }

    func cancelWirelessPair() {
        pairPollTimer?.invalidate()
        pairPollTimer = nil
        wirelessPairCode = nil
        wirelessPairRequestId = nil
        wirelessPairHost = nil
    }

    private func pollWirelessPair() {
        guard let reqId = wirelessPairRequestId, let pairHost = wirelessPairHost else {
            cancelWirelessPair()
            return
        }
        postJson(path: "api/pair/poll", body: ["host": pairHost, "requestId": reqId]) { [weak self] data in
            guard let self,
                  let data,
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return }
            if obj["approved"] as? Bool == true {
                self.cancelWirelessPair()
                self.connectTokenInput = ""
                self.showConnectSheet = false
                self.connectFeedback = "Paired wirelessly with \(obj["model"] as? String ?? "Galaxy S25")!"
                self.refresh()
                self.loadDualFiles()
                self.refreshContinuityState()
            } else if let status = obj["status"] as? String, status == "denied" || status == "expired" {
                self.cancelWirelessPair()
                self.connectFeedback = status == "denied" ? "Pairing declined on Galaxy S25" : "Pairing code expired — try again"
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

    func beginShutdown(completion: @escaping () -> Void) {
        if teardownCompleted {
            completion()
            return
        }
        shutdownCompletions.append(completion)
        if isShuttingDown { return }
        isShuttingDown = true
        busyMessage = "Stopping services & unmounting Finder..."

        timer?.invalidate()
        timer = nil
        sseTask?.cancel()
        sseTask = nil
        stopAllLocalServicesForIdleOrExit()

        let proc = childDaemon
        let cliPath = cliExecutablePath()
        let shutdownUrl = baseURL.appendingPathComponent("api/shutdown")
        let sess = session

        DispatchQueue.global(qos: .userInitiated).async { [weak self] in
            let finishOnce: @Sendable () -> Void = {
                DispatchQueue.main.async {
                    guard let self, !self.teardownCompleted else { return }
                    self.teardownCompleted = true
                    let callbacks = self.shutdownCompletions
                    self.shutdownCompletions.removeAll()
                    for cb in callbacks { cb() }
                }
            }

            // Hard bound so Quit never hangs waiting for stuck Finder/daemon sockets
            DispatchQueue.global(qos: .userInitiated).asyncAfter(deadline: .now() + 3.2) {
                finishOnce()
            }

            let sem = DispatchSemaphore(value: 0)
            var req = URLRequest(url: shutdownUrl)
            req.httpMethod = "POST"
            req.httpBody = Data("{}".utf8)
            req.timeoutInterval = 0.7
            sess.dataTask(with: req) { _, _, _ in sem.signal() }.resume()
            _ = sem.wait(timeout: .now() + 0.75)

            if let proc, proc.isRunning {
                proc.terminate()
                let waitEnd = Date().addingTimeInterval(0.35)
                while proc.isRunning && Date() < waitEnd { Thread.sleep(forTimeInterval: 0.04) }
                if proc.isRunning { Darwin.kill(proc.processIdentifier, SIGKILL) }
            }

            let stopProc = Self.pythonCliProcess(cliPath: cliPath, command: "stop")
            stopProc.standardOutput = FileHandle.nullDevice
            stopProc.standardError = FileHandle.nullDevice
            if (try? stopProc.run()) != nil {
                let deadline = Date().addingTimeInterval(2.0)
                while stopProc.isRunning && Date() < deadline {
                    Thread.sleep(forTimeInterval: 0.05)
                }
                if stopProc.isRunning { stopProc.terminate() }
            }
            finishOnce()
        }
    }

    func shutdownAndQuit() {
        beginShutdown {
            NSApp.terminate(nil)
        }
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
