import AppKit
import SwiftUI

@MainActor
final class S25MirrorViewModel: ObservableObject {
    @Published var frameImage: NSImage?
    @Published var statusText: String = "Connecting to Galaxy S25..."
    @Published var inputHint: String?
    @Published var typingDraft: String = ""
    @Published var isStreaming: Bool = false

    private var streamTask: Task<Void, Never>?
    private var lastJpeg: Data?
    private let baseURL = URL(string: "http://127.0.0.1:8765")!
    private let session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.connectionProxyDictionary = [:]
        return URLSession(configuration: cfg)
    }()

    private func loadPhoneCfg() -> (host: String, port: Int, token: String)? {
        let url = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".airbridge/config.json")
        guard let data = try? Data(contentsOf: url),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let host = obj["host"] as? String, !host.isEmpty,
              let tok = obj["token"] as? String, !tok.isEmpty else { return nil }
        return (host, (obj["port"] as? Int) ?? 8787, tok)
    }

    func start() {
        stopStreamOnly()
        isStreaming = true
        statusText = "Requesting screen share on Galaxy S25 (tap Start now if prompted)..."

        postControl(path: "api/continuity/s25-screen/start", body: [:]) { [weak self] _ in
            self?.connectMjpeg()
        }
    }

    func nudgeConnect() {
        if streamTask == nil && isStreaming {
            connectMjpeg()
        }
    }

    func stopAndNotifyPhone() {
        isStreaming = false
        stopStreamOnly()
        postControl(path: "api/continuity/s25-screen/stop", body: [:]) { _ in }
    }

    private func stopStreamOnly() {
        streamTask?.cancel()
        streamTask = nil
    }

    private func connectMjpeg() {
        streamTask?.cancel()
        streamTask = Task { [weak self] in
            guard let self else { return }
            while !Task.isCancelled && self.isStreaming {
                guard let cfg = await MainActor.run(body: { self.loadPhoneCfg() }),
                      let url = URL(string: "http://\(cfg.host):\(cfg.port)/api/v1/continuity/screen/stream") else {
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    continue
                }
                var req = URLRequest(url: url)
                req.setValue(cfg.token, forHTTPHeaderField: "X-AirBridge-Token")
                req.timeoutInterval = 300
                do {
                    let (bytes, _) = try await self.session.bytes(for: req)
                    var iter = bytes.makeAsyncIterator()
                    while !Task.isCancelled && self.isStreaming {
                        var contentLen = -1
                        var sawHdr = false
                        while !Task.isCancelled && self.isStreaming {
                            guard let line = try await Self.readLine(&iter) else { throw URLError(.networkConnectionLost) }
                            if line.isEmpty {
                                if sawHdr { break }
                                continue
                            }
                            sawHdr = true
                            if line.lowercased().hasPrefix("content-length:") {
                                contentLen = Int(line.split(separator: ":", maxSplits: 1).last?.trimmingCharacters(in: .whitespaces) ?? "") ?? -1
                            }
                        }
                        if contentLen <= 0 || contentLen > 12 * 1024 * 1024 { continue }
                        var frame = Data(capacity: contentLen)
                        while frame.count < contentLen && !Task.isCancelled {
                            guard let b = try await iter.next() else { break }
                            frame.append(b)
                        }
                        if frame.count == contentLen, let img = NSImage(data: frame) {
                            await MainActor.run {
                                self.lastJpeg = frame
                                self.frameImage = img
                                self.statusText = "Live Wi-Fi Mirror"
                            }
                        }
                    }
                } catch {
                    try? await Task.sleep(nanoseconds: 900_000_000)
                }
            }
        }
    }

    func sendRemoteInput(_ payload: [String: Any]) {
        postControl(path: "api/continuity/s25-screen/input", body: payload) { [weak self] data in
            guard let data,
                  let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  obj["ok"] as? Bool == false,
                  let err = obj["error"] as? String else {
                Task { @MainActor in self?.inputHint = nil }
                return
            }
            Task { @MainActor in self?.inputHint = err }
        }
    }

    func snapScreenshotToClipboard() {
        guard let data = lastJpeg, let img = NSImage(data: data) else { return }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.writeObjects([img])
        let dest = FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Desktop/S25-Screen-\(Int(Date().timeIntervalSince1970)).jpg")
        try? data.write(to: dest)
        inputHint = "Screenshot copied & saved to Desktop"
    }

    private func postControl(path: String, body: [String: Any], completion: @escaping (Data?) -> Void) {
        var req = URLRequest(url: baseURL.appendingPathComponent(path))
        req.httpMethod = "POST"
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)
        req.timeoutInterval = 8.0
        session.dataTask(with: req) { data, _, _ in
            Task { @MainActor in completion(data) }
        }.resume()
    }

    private static func readLine(_ iter: inout URLSession.AsyncBytes.AsyncIterator) async throws -> String? {
        var bytes: [UInt8] = []
        while let b = try await iter.next() {
            if b == 10 {
                if bytes.last == 13 { bytes.removeLast() }
                return String(bytes: bytes, encoding: .isoLatin1)
            }
            bytes.append(b)
            if bytes.count > 4096 { break }
        }
        return bytes.isEmpty ? nil : String(bytes: bytes, encoding: .isoLatin1)
    }
}

@MainActor
final class S25MirrorWindowController: NSObject, NSWindowDelegate {
    static let shared = S25MirrorWindowController()

    private var window: NSWindow?
    let vm = S25MirrorViewModel()
    var isOpen: Bool { window?.isVisible == true }

    func openWindow(deviceName: String) {
        if let win = window {
            win.title = "\(deviceName) · Wi-Fi Mirror"
            win.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            if !vm.isStreaming { vm.start() }
            return
        }
        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 410, height: 780),
            styleMask: [.titled, .closable, .miniaturizable, .resizable],
            backing: .buffered,
            defer: false
        )
        win.title = "\(deviceName) · Wi-Fi Mirror"
        win.appearance = NSAppearance(named: .darkAqua)
        win.backgroundColor = NSColor(red: 0.04, green: 0.06, blue: 0.09, alpha: 1.0)
        win.delegate = self
        win.isReleasedWhenClosed = false
        win.contentView = NSHostingView(rootView: S25MirrorView(vm: vm))
        win.center()
        win.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        self.window = win
        vm.start()
    }

    func close() {
        vm.stopAndNotifyPhone()
        window?.close()
    }

    func windowWillClose(_ notification: Notification) {
        vm.stopAndNotifyPhone()
    }
}

private struct ScrollWheelOverlay: NSViewRepresentable {
    let onScroll: (Double, Double, Double, Double) -> Void

    func makeNSView(context: Context) -> ScrollCatcherNSView {
        let v = ScrollCatcherNSView()
        v.onScroll = onScroll
        return v
    }

    func updateNSView(_ nsView: ScrollCatcherNSView, context: Context) {
        nsView.onScroll = onScroll
    }
}

private final class ScrollCatcherNSView: NSView {
    var onScroll: ((Double, Double, Double, Double) -> Void)?
    override func hitTest(_ point: NSPoint) -> NSView? { return nil }
    override func scrollWheel(with event: NSEvent) {
        let pt = convert(event.locationInWindow, from: nil)
        let nx = Double(max(0, min(1, pt.x / max(1, bounds.width))))
        let ny = Double(max(0, min(1, 1.0 - (pt.y / max(1, bounds.height)))))
        onScroll?(nx, ny, Double(event.scrollingDeltaX), Double(event.scrollingDeltaY))
    }
}

private struct S25MirrorView: View {
    @ObservedObject var vm: S25MirrorViewModel

    var body: some View {
        VStack(spacing: 0) {
            GeometryReader { geo in
                ZStack {
                    Color.black
                    if let img = vm.frameImage {
                        Image(nsImage: img)
                            .resizable()
                            .aspectRatio(contentMode: .fit)
                            .frame(width: geo.size.width, height: geo.size.height)
                            .gesture(
                                DragGesture(minimumDistance: 0)
                                    .onEnded { val in
                                        let p1 = mapPoint(val.startLocation, viewSize: geo.size, imgSize: img.size)
                                        let p2 = mapPoint(val.location, viewSize: geo.size, imgSize: img.size)
                                        let dist = hypot(val.location.x - val.startLocation.x, val.location.y - val.startLocation.y)
                                        if dist < 8 {
                                            vm.sendRemoteInput(["action": "tap", "x": p2.x, "y": p2.y])
                                        } else {
                                            vm.sendRemoteInput(["action": "swipe", "x": p1.x, "y": p1.y, "x2": p2.x, "y2": p2.y])
                                        }
                                    }
                            )
                            .overlay(
                                ScrollWheelOverlay { nx, ny, dx, dy in
                                    vm.sendRemoteInput(["action": "scroll", "x": nx, "y": ny, "dx": dx, "dy": dy])
                                }
                            )
                    } else {
                        VStack(spacing: 10) {
                            Image(systemName: "iphone.radiowaves.left.and.right")
                                .font(.system(size: 32))
                                .foregroundStyle(ObsGlass.accent)
                            Text(vm.statusText)
                                .font(.system(size: 13))
                                .foregroundStyle(ObsGlass.textSecondary)
                                .multilineTextAlignment(.center)
                                .padding(.horizontal, 24)
                        }
                    }
                }
            }

            if let hint = vm.inputHint {
                Text(hint)
                    .font(.system(size: 11))
                    .foregroundStyle(ObsGlass.paused)
                    .lineLimit(2)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.black.opacity(0.65))
            }

            VStack(spacing: 8) {
                HStack(spacing: 6) {
                    TextField("Type text into S25...", text: $vm.typingDraft)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .background(Color.black.opacity(0.38), in: RoundedRectangle(cornerRadius: 7))
                        .onSubmit {
                            let t = vm.typingDraft
                            guard !t.isEmpty else { return }
                            vm.sendRemoteInput(["action": "text", "text": t])
                            vm.typingDraft = ""
                        }
                    GlassActionButton(title: "Type", icon: "keyboard", primary: true, disabled: vm.typingDraft.isEmpty) {
                        let t = vm.typingDraft
                        guard !t.isEmpty else { return }
                        vm.sendRemoteInput(["action": "text", "text": t])
                        vm.typingDraft = ""
                    }
                }

                HStack(spacing: 8) {
                    GlassIconButton(systemName: "chevron.backward", label: "Android Back") {
                        vm.sendRemoteInput(["action": "back"])
                    }
                    GlassIconButton(systemName: "circle", label: "Android Home") {
                        vm.sendRemoteInput(["action": "home"])
                    }
                    GlassIconButton(systemName: "square.stack", label: "Android Recents") {
                        vm.sendRemoteInput(["action": "recents"])
                    }
                    GlassIconButton(systemName: "bell", label: "Open S25 Notifications") {
                        vm.sendRemoteInput(["action": "notifications"])
                    }
                    GlassIconButton(systemName: "lock", label: "Lock S25") {
                        vm.sendRemoteInput(["action": "lock"])
                    }
                    Spacer()
                    GlassIconButton(systemName: "arrow.up", label: "Scroll Up") {
                        vm.sendRemoteInput(["action": "scroll", "x": 0.5, "y": 0.5, "dx": 0, "dy": 80])
                    }
                    GlassIconButton(systemName: "arrow.down", label: "Scroll Down") {
                        vm.sendRemoteInput(["action": "scroll", "x": 0.5, "y": 0.5, "dx": 0, "dy": -80])
                    }
                    GlassIconButton(systemName: "camera", label: "Capture Screen Snapshot") {
                        vm.snapScreenshotToClipboard()
                    }
                }
            }
            .padding(10)
            .background(ObsGlass.surfaceElevated)
        }
        .foregroundStyle(ObsGlass.textPrimary)
    }

    private func mapPoint(_ pt: CGPoint, viewSize: CGSize, imgSize: CGSize) -> (x: Double, y: Double) {
        guard viewSize.width > 0, viewSize.height > 0, imgSize.width > 0, imgSize.height > 0 else { return (0.5, 0.5) }
        let viewAspect = viewSize.width / viewSize.height
        let imgAspect = imgSize.width / imgSize.height
        let renderW: CGFloat
        let renderH: CGFloat
        if viewAspect > imgAspect {
            renderH = viewSize.height
            renderW = renderH * imgAspect
        } else {
            renderW = viewSize.width
            renderH = renderW / imgAspect
        }
        let offX = (viewSize.width - renderW) / 2
        let offY = (viewSize.height - renderH) / 2
        let nx = Double(max(0, min(1, (pt.x - offX) / max(1, renderW))))
        let ny = Double(max(0, min(1, (pt.y - offY) / max(1, renderH))))
        return (nx, ny)
    }
}
