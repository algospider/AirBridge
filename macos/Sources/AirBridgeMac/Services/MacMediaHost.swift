import AppKit
import ApplicationServices
import AVFoundation
import CoreGraphics
import CoreImage
import CoreMedia
import CoreVideo
import CryptoKit
import Foundation
import ScreenCaptureKit

struct MacMediaPermissions {
    let screenRecording: Bool
    let accessibility: Bool
    let camera: Bool
    let microphone: Bool
}

@MainActor
enum MacMediaPermissionHelper {
    static func current() -> MacMediaPermissions {
        MacMediaPermissions(
            screenRecording: CGPreflightScreenCaptureAccess(),
            accessibility: AXIsProcessTrusted(),
            camera: AVCaptureDevice.authorizationStatus(for: .video) == .authorized,
            microphone: AVCaptureDevice.authorizationStatus(for: .audio) == .authorized
        )
    }

    static func requestScreenRecording() {
        _ = CGRequestScreenCaptureAccess()
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture") {
            NSWorkspace.shared.open(url)
        }
    }

    static func requestAccessibility() {
        let opts = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(opts)
    }

    static func requestCamera() {
        AVCaptureDevice.requestAccess(for: .video) { _ in }
    }

    static func requestMicrophone() {
        AVCaptureDevice.requestAccess(for: .audio) { _ in }
    }
}

private final class VirtualDisplayHolder: @unchecked Sendable {
    private let lock = NSLock()
    private var virtualDisplay: AnyObject?
    private(set) var displayID: CGDirectDisplayID = 0

    func ensureDisplay(width: Int = 1600, height: Int = 900) -> CGDirectDisplayID {
        lock.lock()
        defer { lock.unlock() }
        if displayID != 0 { return displayID }
        guard let descClass = NSClassFromString("CGVirtualDisplayDescriptor") as? NSObject.Type,
              let modeClass = NSClassFromString("CGVirtualDisplayMode") as? NSObject.Type,
              let settingsClass = NSClassFromString("CGVirtualDisplaySettings") as? NSObject.Type,
              let displayClass = NSClassFromString("CGVirtualDisplay") as? NSObject.Type else {
            return 0
        }
        let descriptor = descClass.init()
        descriptor.setValue("AirBridge S25 Display", forKey: "name")
        descriptor.setValue(UInt32(0xAB30), forKey: "vendorID")
        descriptor.setValue(UInt32(0x0025), forKey: "productID")
        descriptor.setValue(UInt32(1), forKey: "serialNumber")
        descriptor.setValue(UInt32(width), forKey: "maxPixelsWide")
        descriptor.setValue(UInt32(height), forKey: "maxPixelsHigh")
        descriptor.setValue(CGSize(width: 148, height: 83), forKey: "sizeInMillimeters")

        let allocObj = displayClass.perform(NSSelectorFromString("alloc"))?.takeUnretainedValue() as AnyObject
        let initSel = NSSelectorFromString("initWithDescriptor:")
        guard allocObj.responds(to: initSel) else { return 0 }
        typealias InitFn = @convention(c) (AnyObject, Selector, AnyObject) -> AnyObject?
        let initImp = (allocObj as? NSObject)?.method(for: initSel)
        guard let imp = initImp else { return 0 }
        let fn = unsafeBitCast(imp, to: InitFn.self)
        guard let activeDisplay = fn(allocObj, initSel, descriptor) else { return 0 }

        let mode = modeClass.init()
        mode.setValue(UInt32(width), forKey: "width")
        mode.setValue(UInt32(height), forKey: "height")
        mode.setValue(Double(60.0), forKey: "refreshRate")

        let settings = settingsClass.init()
        settings.setValue([mode], forKey: "modes")
        settings.setValue(true, forKey: "hiDPI")

        let applySel = NSSelectorFromString("applySettings:")
        if activeDisplay.responds(to: applySel), let aImp = (activeDisplay as? NSObject)?.method(for: applySel) {
            typealias ApplyFn = @convention(c) (AnyObject, Selector, AnyObject) -> Bool
            let applyFn = unsafeBitCast(aImp, to: ApplyFn.self)
            _ = applyFn(activeDisplay, applySel, settings)
        }

        let idSel = NSSelectorFromString("displayID")
        if activeDisplay.responds(to: idSel), let iImp = (activeDisplay as? NSObject)?.method(for: idSel) {
            typealias IdFn = @convention(c) (AnyObject, Selector) -> CGDirectDisplayID
            let idFn = unsafeBitCast(iImp, to: IdFn.self)
            displayID = idFn(activeDisplay, idSel)
        }
        virtualDisplay = activeDisplay
        return displayID
    }

    func tearDown() {
        lock.lock()
        virtualDisplay = nil
        displayID = 0
        lock.unlock()
    }
}

private final class FrameBroadcaster: @unchecked Sendable {
    private let lock = NSLock()
    private var latestFrame: Data?
    private var seq: UInt64 = 0
    private var waiters: [DispatchSemaphore] = []
    private(set) var subscriberCount: Int = 0

    func addSubscriber() -> Int {
        lock.lock()
        subscriberCount += 1
        let c = subscriberCount
        lock.unlock()
        return c
    }

    func removeSubscriber() -> Int {
        lock.lock()
        subscriberCount = max(0, subscriberCount - 1)
        let c = subscriberCount
        for w in waiters { w.signal() }
        lock.unlock()
        return c
    }

    func reset() {
        lock.lock()
        subscriberCount = 0
        let ws = waiters
        waiters.removeAll(keepingCapacity: true)
        lock.unlock()
        for w in ws { w.signal() }
    }

    func publish(_ data: Data) {
        lock.lock()
        latestFrame = data
        seq &+= 1
        let ws = waiters
        waiters.removeAll(keepingCapacity: true)
        lock.unlock()
        for w in ws { w.signal() }
    }

    func waitNextFrame(after lastSeq: UInt64, timeout: TimeInterval = 1.0) -> (UInt64, Data?) {
        lock.lock()
        if seq != lastSeq, let f = latestFrame {
            let s = seq
            lock.unlock()
            return (s, f)
        }
        let sem = DispatchSemaphore(value: 0)
        waiters.append(sem)
        lock.unlock()
        _ = sem.wait(timeout: .now() + timeout)
        lock.lock()
        let s = seq
        let f = latestFrame
        lock.unlock()
        return (s, f)
    }
}

private final class AudioChunkBroadcaster: @unchecked Sendable {
    private let lock = NSLock()
    private var subscribers: [ObjectIdentifier: (Data) -> Void] = [:]
    private final class Box {}
    private var boxes: [Box] = []

    var count: Int {
        lock.lock(); defer { lock.unlock() }
        return subscribers.count
    }

    func subscribe(_ handler: @escaping (Data) -> Void) -> AnyObject {
        let b = Box()
        let k = ObjectIdentifier(b)
        lock.lock()
        boxes.append(b)
        subscribers[k] = handler
        lock.unlock()
        return b
    }

    func unsubscribe(_ token: AnyObject) {
        let k = ObjectIdentifier(token)
        lock.lock()
        subscribers.removeValue(forKey: k)
        boxes.removeAll { ObjectIdentifier($0) == k }
        lock.unlock()
    }

    func removeAll() {
        lock.lock()
        subscribers.removeAll()
        boxes.removeAll()
        lock.unlock()
    }

    func publish(_ data: Data) {
        lock.lock()
        let hs = Array(subscribers.values)
        lock.unlock()
        for h in hs { h(data) }
    }
}

private final class MacScreenCaptureSession: NSObject, SCStreamOutput, SCStreamDelegate, @unchecked Sendable {
    let videoBroadcaster = FrameBroadcaster()
    let audioBroadcaster = AudioChunkBroadcaster()
    let extendDisplayHolder = VirtualDisplayHolder()

    private let videoQueue = DispatchQueue(label: "com.algospider.airbridge.screencap")
    private let audioQueue = DispatchQueue(label: "com.algospider.airbridge.screenaud")
    private let ciCtx = CIContext(options: [.useSoftwareRenderer: false])
    private var stream: SCStream?
    private var starting = false
    private let stateLock = NSLock()
    private let isExtendMode: Bool

    init(isExtendMode: Bool = false) {
        self.isExtendMode = isExtendMode
        super.init()
    }

    func retainVideo() {
        let c = videoBroadcaster.addSubscriber()
        if c == 1 && audioBroadcaster.count == 0 { startCaptureIfNeeded() }
    }

    func releaseVideo() {
        let c = videoBroadcaster.removeSubscriber()
        if c == 0 && audioBroadcaster.count == 0 { stopCapture() }
    }

    func forceStop() {
        videoBroadcaster.reset()
        audioBroadcaster.removeAll()
        stopCapture()
    }

    func subscribeAudio(_ handler: @escaping (Data) -> Void) -> AnyObject {
        let wasEmpty = (videoBroadcaster.subscriberCount == 0 && audioBroadcaster.count == 0)
        let tok = audioBroadcaster.subscribe(handler)
        if wasEmpty { startCaptureIfNeeded() }
        return tok
    }

    func unsubscribeAudio(_ tok: AnyObject) {
        audioBroadcaster.unsubscribe(tok)
        if videoBroadcaster.subscriberCount == 0 && audioBroadcaster.count == 0 {
            stopCapture()
        }
    }

    private func finishStart(stream s: SCStream?) {
        stateLock.lock()
        let active = videoBroadcaster.subscriberCount > 0 || audioBroadcaster.count > 0
        if let s, active {
            self.stream = s
        } else if let s {
            Task { try? await s.stopCapture() }
            if isExtendMode { extendDisplayHolder.tearDown() }
        }
        starting = false
        stateLock.unlock()
    }

    private func startCaptureIfNeeded() {
        stateLock.lock()
        if stream != nil || starting {
            stateLock.unlock()
            return
        }
        starting = true
        stateLock.unlock()

        Task {
            do {
                var targetDisplayID: CGDirectDisplayID = CGMainDisplayID()
                if self.isExtendMode {
                    let extId = self.extendDisplayHolder.ensureDisplay(width: 1600, height: 900)
                    if extId != 0 {
                        targetDisplayID = extId
                        try? await Task.sleep(nanoseconds: 350_000_000)
                    }
                }

                let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: true)
                let display = content.displays.first(where: { $0.displayID == targetDisplayID }) ?? content.displays.first
                guard let display else {
                    self.finishStart(stream: nil)
                    return
                }

                let filter = SCContentFilter(display: display, excludingWindows: [])
                let cfg = SCStreamConfiguration()
                let maxW = 1440.0
                let scale = min(1.0, maxW / Double(max(1, display.width)))
                cfg.width = max(320, Int(Double(display.width) * scale) & ~1)
                cfg.height = max(240, Int(Double(display.height) * scale) & ~1)
                cfg.minimumFrameInterval = CMTime(value: 1, timescale: 20)
                cfg.pixelFormat = kCVPixelFormatType_32BGRA
                cfg.showsCursor = true
                cfg.capturesAudio = true
                cfg.sampleRate = 48000
                cfg.channelCount = 1
                cfg.excludesCurrentProcessAudio = true

                let s = SCStream(filter: filter, configuration: cfg, delegate: self)
                try s.addStreamOutput(self, type: .screen, sampleHandlerQueue: self.videoQueue)
                try s.addStreamOutput(self, type: .audio, sampleHandlerQueue: self.audioQueue)
                try await s.startCapture()
                self.finishStart(stream: s)
            } catch {
                self.finishStart(stream: nil)
            }
        }
    }

    private func stopCapture() {
        stateLock.lock()
        let s = stream
        stream = nil
        stateLock.unlock()
        if let s {
            Task { try? await s.stopCapture() }
        }
        if isExtendMode {
            extendDisplayHolder.tearDown()
        }
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        if type == .screen {
            guard let pb = sampleBuffer.imageBuffer else { return }
            let ciImage = CIImage(cvPixelBuffer: pb)
            guard let cg = ciCtx.createCGImage(ciImage, from: ciImage.extent) else { return }
            let rep = NSBitmapImageRep(cgImage: cg)
            if let jpg = rep.representation(using: .jpeg, properties: [.compressionFactor: 0.65]) {
                videoBroadcaster.publish(jpg)
            }
        } else if type == .audio {
            guard audioBroadcaster.count > 0,
                  let block = CMSampleBufferGetDataBuffer(sampleBuffer) else { return }
            var totalLen = 0
            var rawPtr: UnsafeMutablePointer<Int8>?
            let status = CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &totalLen, dataPointerOut: &rawPtr)
            guard status == kCMBlockBufferNoErr, let ptr = rawPtr, totalLen >= 4 else { return }
            let sampleCount = totalLen / MemoryLayout<Float>.size
            var pcm16 = Data(count: sampleCount * 2)
            pcm16.withUnsafeMutableBytes { outRaw in
                let dst = outRaw.bindMemory(to: Int16.self)
                ptr.withMemoryRebound(to: Float.self, capacity: sampleCount) { src in
                    for i in 0..<sampleCount {
                        let clamped = max(-1.0, min(1.0, src[i]))
                        dst[i] = Int16(clamped * 32767.0)
                    }
                }
            }
            audioBroadcaster.publish(pcm16)
        }
    }
}

private final class MacCameraCaptureSession: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate, @unchecked Sendable {
    let broadcaster = FrameBroadcaster()
    private let queue = DispatchQueue(label: "com.algospider.airbridge.maccam")
    private let ciCtx = CIContext(options: [.useSoftwareRenderer: false])
    private var session: AVCaptureSession?
    private let lock = NSLock()
    private var lastFrameAt: CFAbsoluteTime = 0

    func retainAndEnsureRunning() {
        if broadcaster.addSubscriber() == 1 { start() }
    }

    func releaseSubscriber() {
        if broadcaster.removeSubscriber() == 0 { stop() }
    }

    func forceStop() {
        broadcaster.reset()
        stop()
    }

    private func start() {
        lock.lock()
        defer { lock.unlock() }
        if session != nil { return }
        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device) else { return }
        let sess = AVCaptureSession()
        sess.sessionPreset = .hd1280x720
        if sess.canAddInput(input) { sess.addInput(input) }
        let out = AVCaptureVideoDataOutput()
        out.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA]
        out.alwaysDiscardsLateVideoFrames = true
        out.setSampleBufferDelegate(self, queue: queue)
        if sess.canAddOutput(out) { sess.addOutput(out) }
        session = sess
        queue.async { sess.startRunning() }
    }

    private func stop() {
        lock.lock()
        let s = session
        session = nil
        lock.unlock()
        if let s { queue.async { s.stopRunning() } }
    }

    func captureOutput(_ output: AVCaptureOutput, didOutput sampleBuffer: CMSampleBuffer, from connection: AVCaptureConnection) {
        let now = CFAbsoluteTimeGetCurrent()
        if now - lastFrameAt < 0.045 { return }
        lastFrameAt = now
        guard let pb = sampleBuffer.imageBuffer else { return }
        let ciImage = CIImage(cvPixelBuffer: pb)
        guard let cg = ciCtx.createCGImage(ciImage, from: ciImage.extent) else { return }
        let rep = NSBitmapImageRep(cgImage: cg)
        if let jpg = rep.representation(using: .jpeg, properties: [.compressionFactor: 0.70]) {
            broadcaster.publish(jpg)
        }
    }
}

private final class MacMicCaptureSession: @unchecked Sendable {
    private let lock = NSLock()
    private var engine: AVAudioEngine?
    private var converter: AVAudioConverter?
    private var subscribers: [ObjectIdentifier: ([Data]) -> Void] = [:]
    private final class TokenBox {}
    private var activeBoxes: [TokenBox] = []

    func subscribe(_ handler: @escaping ([Data]) -> Void) -> AnyObject {
        let box = TokenBox()
        let key = ObjectIdentifier(box)
        lock.lock()
        activeBoxes.append(box)
        subscribers[key] = handler
        let needStart = subscribers.count == 1
        lock.unlock()
        if needStart { startEngine() }
        return box
    }

    func unsubscribe(_ token: AnyObject) {
        let key = ObjectIdentifier(token)
        lock.lock()
        subscribers.removeValue(forKey: key)
        activeBoxes.removeAll { ObjectIdentifier($0) == key }
        let needStop = subscribers.isEmpty
        lock.unlock()
        if needStop { stopEngine() }
    }

    func forceStop() {
        lock.lock()
        subscribers.removeAll()
        activeBoxes.removeAll()
        lock.unlock()
        stopEngine()
    }

    private func startEngine() {
        let eng = AVAudioEngine()
        let input = eng.inputNode
        let hwFmt = input.outputFormat(forBus: 0)
        guard hwFmt.sampleRate > 0,
              let targetFmt = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 48000, channels: 1, interleaved: true),
              let conv = AVAudioConverter(from: hwFmt, to: targetFmt) else { return }

        converter = conv
        engine = eng
        input.installTap(onBus: 0, bufferSize: 1024, format: hwFmt) { [weak self] buf, _ in
            guard let self, let conv = self.converter else { return }
            let ratio = 48000.0 / hwFmt.sampleRate
            let outCap = AVAudioFrameCount(Double(buf.frameLength) * ratio + 32)
            guard let outBuf = AVAudioPCMBuffer(pcmFormat: targetFmt, frameCapacity: outCap) else { return }
            var err: NSError?
            var consumed = false
            conv.convert(to: outBuf, error: &err) { _, status in
                if consumed {
                    status.pointee = .noDataNow
                    return nil
                }
                consumed = true
                status.pointee = .haveData
                return buf
            }
            guard err == nil, outBuf.frameLength > 0, let ptr = outBuf.int16ChannelData else { return }
            let byteCount = Int(outBuf.frameLength) * 2
            let chunk = Data(bytes: ptr[0], count: byteCount)
            self.lock.lock()
            let handlers = Array(self.subscribers.values)
            self.lock.unlock()
            for h in handlers { h([chunk]) }
        }
        try? eng.start()
    }

    private func stopEngine() {
        lock.lock()
        let eng = engine
        engine = nil
        converter = nil
        lock.unlock()
        eng?.inputNode.removeTap(onBus: 0)
        eng?.stop()
    }
}

private enum MacInputInjector {
    private static let lock = NSLock()
    private static var lastPoint: CGPoint = {
        let b = CGDisplayBounds(CGMainDisplayID())
        return CGPoint(x: b.midX, y: b.midY)
    }()

    static func handle(_ obj: [String: Any], extendDisplayID: CGDirectDisplayID) -> (status: Int, body: [String: Any]) {
        guard AXIsProcessTrusted() else {
            DispatchQueue.main.async { MacMediaPermissionHelper.requestAccessibility() }
            return (403, [
                "ok": false,
                "permissionRequired": "accessibility",
                "error": "Enable Accessibility for AirBridge in macOS System Settings -> Privacy & Security"
            ])
        }

        let action = (obj["action"] as? String) ?? ""
        let isExtend = (obj["displayMode"] as? String) == "extend" && extendDisplayID != 0
        let bounds = CGDisplayBounds(isExtend ? extendDisplayID : CGMainDisplayID())
        let source = CGEventSource(stateID: .combinedSessionState)

        func resolvedPoint() -> CGPoint {
            lock.lock()
            defer { lock.unlock() }
            if let nx = obj["x"] as? Double, let ny = obj["y"] as? Double {
                let cx = bounds.origin.x + CGFloat(max(0.0, min(1.0, nx))) * bounds.width
                let cy = bounds.origin.y + CGFloat(max(0.0, min(1.0, ny))) * bounds.height
                lastPoint = CGPoint(x: cx, y: cy)
            }
            return lastPoint
        }

        switch action {
        case "click", "click_current":
            let pt = action == "click_current" ? { lock.lock(); defer { lock.unlock() }; return lastPoint }() : resolvedPoint()
            CGEvent(mouseEventSource: source, mouseType: .leftMouseDown, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
            usleep(12_000)
            CGEvent(mouseEventSource: source, mouseType: .leftMouseUp, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        case "double_click":
            let pt = resolvedPoint()
            for count in 1...2 {
                let d = CGEvent(mouseEventSource: source, mouseType: .leftMouseDown, mouseCursorPosition: pt, mouseButton: .left)
                let u = CGEvent(mouseEventSource: source, mouseType: .leftMouseUp, mouseCursorPosition: pt, mouseButton: .left)
                d?.setIntegerValueField(.mouseEventClickState, value: Int64(count))
                u?.setIntegerValueField(.mouseEventClickState, value: Int64(count))
                d?.post(tap: .cghidEventTap)
                u?.post(tap: .cghidEventTap)
            }
        case "right_click":
            let pt = resolvedPoint()
            CGEvent(mouseEventSource: source, mouseType: .rightMouseDown, mouseCursorPosition: pt, mouseButton: .right)?.post(tap: .cghidEventTap)
            usleep(12_000)
            CGEvent(mouseEventSource: source, mouseType: .rightMouseUp, mouseCursorPosition: pt, mouseButton: .right)?.post(tap: .cghidEventTap)
        case "down":
            let pt = resolvedPoint()
            CGEvent(mouseEventSource: source, mouseType: .leftMouseDown, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        case "drag_move":
            let pt = resolvedPoint()
            CGEvent(mouseEventSource: source, mouseType: .leftMouseDragged, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        case "up":
            lock.lock(); let pt = lastPoint; lock.unlock()
            CGEvent(mouseEventSource: source, mouseType: .leftMouseUp, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        case "move_rel":
            let dx = CGFloat((obj["dx"] as? Double) ?? 0) * 1.4
            let dy = CGFloat((obj["dy"] as? Double) ?? 0) * 1.4
            lock.lock()
            let nx = max(bounds.minX, min(bounds.maxX - 1, lastPoint.x + dx))
            let ny = max(bounds.minY, min(bounds.maxY - 1, lastPoint.y + dy))
            lastPoint = CGPoint(x: nx, y: ny)
            let pt = lastPoint
            lock.unlock()
            CGEvent(mouseEventSource: source, mouseType: .mouseMoved, mouseCursorPosition: pt, mouseButton: .left)?.post(tap: .cghidEventTap)
        case "scroll":
            let dy = Int32((obj["dy"] as? Double) ?? 0)
            let dx = Int32((obj["dx"] as? Double) ?? 0)
            CGEvent(scrollWheelEvent2Source: source, units: .pixel, wheelCount: 2, wheel1: dy, wheel2: dx, wheel3: 0)?.post(tap: .cghidEventTap)
        case "text":
            let text = (obj["text"] as? String) ?? ""
            for ch in text {
                let utf16 = Array(String(ch).utf16)
                let kd = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: true)
                let ku = CGEvent(keyboardEventSource: source, virtualKey: 0, keyDown: false)
                kd?.keyboardSetUnicodeString(stringLength: utf16.count, unicodeString: utf16)
                ku?.keyboardSetUnicodeString(stringLength: utf16.count, unicodeString: utf16)
                kd?.post(tap: .cghidEventTap)
                ku?.post(tap: .cghidEventTap)
            }
        case "key":
            postNamedKey((obj["key"] as? String) ?? "", source: source)
        default:
            return (400, ["ok": false, "error": "Unknown input action"])
        }
        return (200, ["ok": true])
    }

    static func handleRemote(_ command: String) -> (status: Int, body: [String: Any]) {
        switch command {
        case "play_pause": postMediaKey(16) // NX_KEYTYPE_PLAY
        case "next": postMediaKey(17) // NX_KEYTYPE_NEXT
        case "previous": postMediaKey(18) // NX_KEYTYPE_PREVIOUS
        case "vol_up": postMediaKey(0) // NX_KEYTYPE_SOUND_UP
        case "vol_down": postMediaKey(1) // NX_KEYTYPE_SOUND_DOWN
        case "mute": postMediaKey(7) // NX_KEYTYPE_MUTE
        case "lock":
            let p = Process()
            p.executableURL = URL(fileURLWithPath: "/usr/bin/pmset")
            p.arguments = ["displaysleepnow"]
            try? p.run()
        default:
            return (400, ["ok": false, "error": "Unknown remote command"])
        }
        return (200, ["ok": true])
    }

    private static func postMediaKey(_ key: Int32) {
        DispatchQueue.main.async {
            for down in [true, false] {
                let flags = NSEvent.ModifierFlags(rawValue: down ? 0xa00 : 0xb00)
                let data1 = Int((key << 16) | (down ? (0xa << 8) : (0xb << 8)))
                if let ev = NSEvent.otherEvent(
                    with: .systemDefined,
                    location: .zero,
                    modifierFlags: flags,
                    timestamp: 0,
                    windowNumber: 0,
                    context: nil,
                    subtype: 8,
                    data1: data1,
                    data2: -1
                ) {
                    ev.cgEvent?.post(tap: .cghidEventTap)
                }
            }
        }
    }

    private static func postNamedKey(_ key: String, source: CGEventSource?) {
        func send(_ code: CGKeyCode, flags: CGEventFlags = []) {
            let d = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: true)
            let u = CGEvent(keyboardEventSource: source, virtualKey: code, keyDown: false)
            if !flags.isEmpty {
                d?.flags = flags
                u?.flags = flags
            }
            d?.post(tap: .cghidEventTap)
            u?.post(tap: .cghidEventTap)
        }
        switch key {
        case "enter": send(36)
        case "tab": send(48)
        case "space": send(49)
        case "backspace": send(51)
        case "escape": send(53)
        case "left": send(123)
        case "right": send(124)
        case "down": send(125)
        case "up": send(126)
        case "cmd_space": send(49, flags: .maskCommand)
        case "cmd_tab": send(48, flags: .maskCommand)
        case "cmd_c": send(8, flags: .maskCommand)
        case "cmd_v": send(9, flags: .maskCommand)
        default: break
        }
    }
}

final class MacMediaHostServer: @unchecked Sendable {
    private let port: UInt16
    private let mirrorScreenSession = MacScreenCaptureSession(isExtendMode: false)
    private let extendScreenSession = MacScreenCaptureSession(isExtendMode: true)
    private let cameraSession = MacCameraCaptureSession()
    private let micSession = MacMicCaptureSession()
    private let phoneCamBroadcaster = FrameBroadcaster()
    private let phoneCamTimestampLock = NSLock()
    private var lastRealPhoneFrameAt: CFAbsoluteTime = 0
    private lazy var placeholderSlateJpeg: Data = Self.renderPlaceholderJpeg(text: "AirBridge · Galaxy S25 Camera")
    var onLoopbackCameraRequested: (() -> Void)?
    private let acceptQueue = DispatchQueue(label: "com.algospider.airbridge.mediahost.accept")
    private let clientQueue = DispatchQueue(label: "com.algospider.airbridge.mediahost.clients", attributes: .concurrent)
    private let fdLock = NSLock()
    private var activeClientFds = Set<Int32>()
    private var listenFd: Int32 = -1
    private var running = false

    private func registerFd(_ fd: Int32) {
        fdLock.lock()
        activeClientFds.insert(fd)
        fdLock.unlock()
    }

    private func closeTrackedFd(_ fd: Int32) {
        fdLock.lock()
        let existed = activeClientFds.remove(fd) != nil
        fdLock.unlock()
        if existed {
            Darwin.shutdown(fd, SHUT_RDWR)
            Darwin.close(fd)
        }
    }

    init(port: UInt16 = 8789) {
        self.port = port
    }

    func start() {
        if running { return }
        signal(SIGPIPE, SIG_IGN)
        let fd = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        guard fd >= 0 else { return }
        var yes: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &yes, socklen_t(MemoryLayout<Int32>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        addr.sin_addr = in_addr(s_addr: INADDR_ANY)

        let bound = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bound == 0, Darwin.listen(fd, 32) == 0 else {
            Darwin.close(fd)
            return
        }
        listenFd = fd
        running = true

        acceptQueue.async { [weak self] in
            guard let self else { return }
            while self.running {
                var cAddr = sockaddr_in()
                var cLen = socklen_t(MemoryLayout<sockaddr_in>.size)
                let cfd = withUnsafeMutablePointer(to: &cAddr) {
                    $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                        Darwin.accept(fd, $0, &cLen)
                    }
                }
                if cfd < 0 {
                    if !self.running { break }
                    continue
                }
                let isLoopback = cAddr.sin_addr.s_addr == inet_addr("127.0.0.1")
                self.clientQueue.async {
                    self.handleClient(cfd, isLoopback: isLoopback)
                }
            }
        }
    }

    func stop() {
        if !running && listenFd < 0 {
            mirrorScreenSession.forceStop()
            extendScreenSession.forceStop()
            cameraSession.forceStop()
            micSession.forceStop()
            return
        }
        running = false
        if listenFd >= 0 {
            Darwin.shutdown(listenFd, SHUT_RDWR)
            Darwin.close(listenFd)
            listenFd = -1
        }
        fdLock.lock()
        let openFds = Array(activeClientFds)
        activeClientFds.removeAll()
        fdLock.unlock()
        for cfd in openFds {
            Darwin.shutdown(cfd, SHUT_RDWR)
            Darwin.close(cfd)
        }
        mirrorScreenSession.forceStop()
        extendScreenSession.forceStop()
        cameraSession.forceStop()
        micSession.forceStop()
        phoneCamBroadcaster.reset()
    }

    func publishPhoneCameraFrame(_ jpegData: Data) {
        phoneCamTimestampLock.lock()
        lastRealPhoneFrameAt = CFAbsoluteTimeGetCurrent()
        phoneCamTimestampLock.unlock()
        phoneCamBroadcaster.publish(jpegData)
    }

    private func secondsSinceLastPhoneFrame() -> TimeInterval {
        phoneCamTimestampLock.lock()
        let dt = CFAbsoluteTimeGetCurrent() - lastRealPhoneFrameAt
        phoneCamTimestampLock.unlock()
        return dt
    }

    private func loadPairingConfig() -> (token: String, phoneHost: String, phonePort: Int) {
        let cfgUrl = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".airbridge/config.json")
        guard let data = try? Data(contentsOf: cfgUrl),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return ("", "", 8787)
        }
        return (
            (obj["token"] as? String) ?? "",
            (obj["host"] as? String) ?? "",
            (obj["port"] as? Int) ?? 8787
        )
    }

    private func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let ab = Array(a.utf8)
        let bb = Array(b.utf8)
        guard !ab.isEmpty, ab.count == bb.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<ab.count { diff |= (ab[i] ^ bb[i]) }
        return diff == 0
    }

    private func handleClient(_ fd: Int32, isLoopback: Bool) {
        registerFd(fd)
        defer { closeTrackedFd(fd) }
        var noSigPipe: Int32 = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSigPipe, socklen_t(MemoryLayout<Int32>.size))

        guard let (method, rawPath, headers, body) = readHttpRequest(fd) else { return }
        let parts = rawPath.split(separator: "?", maxSplits: 1)
        let path = String(parts.first ?? "")
        let query = parts.count > 1 ? String(parts[1]) : ""

        if path == "/health" {
            sendJson(fd, status: 200, obj: ["ok": true, "role": "mac-media", "port": Int(port)])
            return
        }

        let cfg = loadPairingConfig()
        let hdrTok = headers["x-airbridge-token"] ?? ""
        if path == "/phone-cam.mjpg" && isLoopback {
            relayPhoneCameraToLoopback(fd)
            return
        }

        guard !cfg.token.isEmpty, constantTimeEquals(hdrTok, cfg.token) else {
            sendJson(fd, status: 401, obj: ["ok": false, "error": "Unauthorized"])
            return
        }

        switch (method, path) {
        case ("GET", "/screen/stream"):
            guard CGPreflightScreenCaptureAccess() else {
                DispatchQueue.main.async { MacMediaPermissionHelper.requestScreenRecording() }
                sendJson(fd, status: 403, obj: [
                    "ok": false,
                    "permissionRequired": "screen_recording",
                    "error": "Enable Screen Recording for AirBridge in System Settings"
                ])
                return
            }
            let session = query.contains("mode=extend") ? extendScreenSession : mirrorScreenSession
            streamMjpeg(fd, broadcaster: session.videoBroadcaster, retain: {
                session.retainVideo()
            }, release: {
                session.releaseVideo()
            })

        case ("GET", "/screen/audio"):
            guard CGPreflightScreenCaptureAccess() else {
                sendJson(fd, status: 403, obj: ["ok": false, "error": "Screen Recording permission required"])
                return
            }
            streamScreenAudio(fd, session: mirrorScreenSession)

        case ("GET", "/camera/stream"):
            let authStatus = AVCaptureDevice.authorizationStatus(for: .video)
            if authStatus == .notDetermined {
                let sem = DispatchSemaphore(value: 0)
                AVCaptureDevice.requestAccess(for: .video) { _ in sem.signal() }
                _ = sem.wait(timeout: .now() + 20)
            }
            guard AVCaptureDevice.authorizationStatus(for: .video) == .authorized else {
                sendJson(fd, status: 403, obj: [
                    "ok": false,
                    "permissionRequired": "camera",
                    "error": "Allow Camera access for AirBridge in System Settings"
                ])
                return
            }
            streamMjpeg(fd, broadcaster: cameraSession.broadcaster, retain: {
                self.cameraSession.retainAndEnsureRunning()
            }, release: {
                self.cameraSession.releaseSubscriber()
            })

        case ("GET", "/mic/stream"):
            let authStatus = AVCaptureDevice.authorizationStatus(for: .audio)
            if authStatus == .notDetermined {
                let sem = DispatchSemaphore(value: 0)
                AVCaptureDevice.requestAccess(for: .audio) { _ in sem.signal() }
                _ = sem.wait(timeout: .now() + 20)
            }
            guard AVCaptureDevice.authorizationStatus(for: .audio) == .authorized else {
                sendJson(fd, status: 403, obj: [
                    "ok": false,
                    "permissionRequired": "microphone",
                    "error": "Allow Microphone access for AirBridge in System Settings"
                ])
                return
            }
            streamMicPcm(fd)

        case ("POST", "/input"):
            guard let obj = try? JSONSerialization.jsonObject(with: body) as? [String: Any] else {
                sendJson(fd, status: 400, obj: ["ok": false, "error": "Invalid JSON"])
                return
            }
            let res = MacInputInjector.handle(obj, extendDisplayID: extendScreenSession.extendDisplayHolder.displayID)
            sendJson(fd, status: res.status, obj: res.body)

        case ("POST", "/remote"):
            guard let obj = try? JSONSerialization.jsonObject(with: body) as? [String: Any],
                  let cmd = obj["command"] as? String else {
                sendJson(fd, status: 400, obj: ["ok": false, "error": "Invalid command"])
                return
            }
            let res = MacInputInjector.handleRemote(cmd)
            sendJson(fd, status: res.status, obj: res.body)

        default:
            sendJson(fd, status: 404, obj: ["ok": false, "error": "Not found"])
        }
    }

    private func streamMjpeg(
        _ fd: Int32,
        broadcaster: FrameBroadcaster,
        retain: () -> Void,
        release: () -> Void
    ) {
        let hdr = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=airbridgeframe\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
        guard writeAll(fd, Data(hdr.utf8)) else { return }
        retain()
        defer { release() }
        var lastSeq: UInt64 = 0
        while running {
            let (seq, frame) = broadcaster.waitNextFrame(after: lastSeq, timeout: 1.0)
            if let frame, seq != lastSeq {
                lastSeq = seq
                let partHdr = "--airbridgeframe\r\nContent-Type: image/jpeg\r\nContent-Length: \(frame.count)\r\n\r\n"
                if !writeAll(fd, Data(partHdr.utf8)) || !writeAll(fd, frame) || !writeAll(fd, Data("\r\n".utf8)) {
                    break
                }
            }
        }
    }

    private func streamScreenAudio(_ fd: Int32, session: MacScreenCaptureSession) {
        let hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/L16; rate=48000; channels=1\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
        guard writeAll(fd, Data(hdr.utf8)) else { return }
        let lock = NSLock()
        var pending: [Data] = []
        let sem = DispatchSemaphore(value: 0)
        var broken = false

        let tok = session.subscribeAudio { chunk in
            lock.lock()
            if pending.count > 48 { pending.removeFirst(pending.count - 24) }
            pending.append(chunk)
            lock.unlock()
            sem.signal()
        }
        defer { session.unsubscribeAudio(tok) }

        while running && !broken {
            _ = sem.wait(timeout: .now() + 0.5)
            lock.lock()
            let batch = pending
            pending.removeAll(keepingCapacity: true)
            lock.unlock()
            for c in batch {
                if !writeAll(fd, c) {
                    broken = true
                    break
                }
            }
        }
    }

    private func streamMicPcm(_ fd: Int32) {
        let hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/L16; rate=48000; channels=1\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
        guard writeAll(fd, Data(hdr.utf8)) else { return }
        let lock = NSLock()
        var pending: [Data] = []
        let sem = DispatchSemaphore(value: 0)
        var broken = false

        let token = micSession.subscribe { chunks in
            lock.lock()
            if pending.count > 48 { pending.removeFirst(pending.count - 24) }
            pending.append(contentsOf: chunks)
            lock.unlock()
            sem.signal()
        }
        defer { micSession.unsubscribe(token) }

        while running && !broken {
            _ = sem.wait(timeout: .now() + 0.5)
            lock.lock()
            let batch = pending
            pending.removeAll(keepingCapacity: true)
            lock.unlock()
            for c in batch {
                if !writeAll(fd, c) {
                    broken = true
                    break
                }
            }
        }
    }

    private func relayPhoneCameraToLoopback(_ fd: Int32) {
        let hdr = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=airbridgeframe\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
        guard writeAll(fd, Data(hdr.utf8)) else { return }

        if let cb = onLoopbackCameraRequested {
            DispatchQueue.main.async { cb() }
        }

        _ = phoneCamBroadcaster.addSubscriber()
        defer { _ = phoneCamBroadcaster.removeSubscriber() }

        func sendJpeg(_ frame: Data) -> Bool {
            let partHdr = "--airbridgeframe\r\nContent-Type: image/jpeg\r\nContent-Length: \(frame.count)\r\n\r\n"
            return writeAll(fd, Data(partHdr.utf8)) && writeAll(fd, frame) && writeAll(fd, Data("\r\n".utf8))
        }

        var lastSeq: UInt64 = 0
        if secondsSinceLastPhoneFrame() > 1.5 {
            if !sendJpeg(placeholderSlateJpeg) { return }
        }

        while running {
            let (seq, frame) = phoneCamBroadcaster.waitNextFrame(after: lastSeq, timeout: 0.45)
            if let frame, seq != lastSeq {
                lastSeq = seq
                if !sendJpeg(frame) { break }
            } else if secondsSinceLastPhoneFrame() > 1.5 {
                // Keep OBS / browser FFmpeg demuxer warm without timeout errors
                if !sendJpeg(placeholderSlateJpeg) { break }
            }
        }
    }

    private static func renderPlaceholderJpeg(text: String) -> Data {
        let w = 1280
        let h = 720
        let cs = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(
            data: nil,
            width: w,
            height: h,
            bitsPerComponent: 8,
            bytesPerRow: w * 4,
            space: cs,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else {
            return Data()
        }
        ctx.setFillColor(red: 0.035, green: 0.055, blue: 0.085, alpha: 1.0)
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        ctx.setFillColor(red: 0.486, green: 0.776, blue: 0.973, alpha: 0.14)
        ctx.fillEllipse(in: CGRect(x: 420, y: 140, width: 440, height: 440))

        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(cgContext: ctx, flipped: false)
        let titleAttr: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 34, weight: .semibold),
            .foregroundColor: NSColor(red: 0.95, green: 0.97, blue: 0.99, alpha: 1.0)
        ]
        let subAttr: [NSAttributedString.Key: Any] = [
            .font: NSFont.systemFont(ofSize: 20, weight: .regular),
            .foregroundColor: NSColor(red: 0.62, green: 0.71, blue: 0.80, alpha: 1.0)
        ]
        let titleStr = NSAttributedString(string: text, attributes: titleAttr)
        let subStr = NSAttributedString(string: "Tap Allow Stream on Galaxy S25 or click Use S25 Cam", attributes: subAttr)
        let tSz = titleStr.size()
        let sSz = subStr.size()
        titleStr.draw(at: NSPoint(x: (CGFloat(w) - tSz.width) / 2, y: CGFloat(h) / 2 + 10))
        subStr.draw(at: NSPoint(x: (CGFloat(w) - sSz.width) / 2, y: CGFloat(h) / 2 - 30))
        NSGraphicsContext.restoreGraphicsState()

        guard let cg = ctx.makeImage() else { return Data() }
        return NSBitmapImageRep(cgImage: cg).representation(using: .jpeg, properties: [.compressionFactor: 0.75]) ?? Data()
    }

    private func readHttpRequest(_ fd: Int32) -> (String, String, [String: String], Data)? {
        var acc = Data()
        var buf = [UInt8](repeating: 0, count: 4096)
        let sep = Data("\r\n\r\n".utf8)
        var headerEndRange: Range<Data.Index>?
        while headerEndRange == nil {
            let n = Darwin.recv(fd, &buf, buf.count, 0)
            if n <= 0 { return nil }
            acc.append(contentsOf: buf[0..<n])
            headerEndRange = acc.range(of: sep)
            if acc.count > 65536 { return nil }
        }
        guard let range = headerEndRange else { return nil }
        let headerStr = String(data: acc[..<range.lowerBound], encoding: .utf8) ?? ""
        let lines = headerStr.components(separatedBy: "\r\n")
        guard let reqLine = lines.first else { return nil }
        let parts = reqLine.split(separator: " ")
        guard parts.count >= 2 else { return nil }
        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            if let idx = line.firstIndex(of: ":") {
                let k = line[..<idx].trimmingCharacters(in: .whitespaces).lowercased()
                let v = line[line.index(after: idx)...].trimmingCharacters(in: .whitespaces)
                headers[k] = v
            }
        }
        let contentLen = min(1024 * 1024, Int(headers["content-length"] ?? "0") ?? 0)
        var body = Data(acc[range.upperBound...])
        while body.count < contentLen {
            let n = Darwin.recv(fd, &buf, buf.count, 0)
            if n <= 0 { break }
            body.append(contentsOf: buf[0..<n])
        }
        if body.count > contentLen { body = body.prefix(contentLen) }
        return (String(parts[0]).uppercased(), String(parts[1]), headers, body)
    }

    private func sendJson(_ fd: Int32, status: Int, obj: [String: Any]) {
        let body = (try? JSONSerialization.data(withJSONObject: obj)) ?? Data("{}".utf8)
        let reason = status == 200 ? "OK" : (status == 401 ? "Unauthorized" : (status == 403 ? "Forbidden" : "Error"))
        let hdr = "HTTP/1.1 \(status) \(reason)\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: \(body.count)\r\nConnection: close\r\n\r\n"
        _ = writeAll(fd, Data(hdr.utf8))
        _ = writeAll(fd, body)
    }

    private func writeAll(_ fd: Int32, _ data: Data) -> Bool {
        data.withUnsafeBytes { rawBuf in
            guard let base = rawBuf.baseAddress else { return true }
            var offset = 0
            while offset < data.count {
                let written = Darwin.send(fd, base.advanced(by: offset), data.count - offset, 0)
                if written <= 0 { return false }
                offset += written
            }
            return true
        }
    }
}
