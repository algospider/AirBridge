import AppKit
import AudioToolbox
import AVFoundation
import CoreAudio
import Foundation

struct MacAudioOutputDevice: Identifiable, Hashable {
    let id: AudioDeviceID
    let name: String
}

enum MacAudioDeviceHelper {
    static func outputDevices() -> [MacAudioOutputDevice] {
        var addr = AudioObjectPropertyAddress(
            mSelector: kAudioHardwarePropertyDevices,
            mScope: kAudioObjectPropertyScopeGlobal,
            mElement: kAudioObjectPropertyElementMain
        )
        var size: UInt32 = 0
        guard AudioObjectGetPropertyDataSize(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size) == noErr else {
            return []
        }
        let count = Int(size) / MemoryLayout<AudioDeviceID>.size
        var ids = [AudioDeviceID](repeating: 0, count: count)
        guard AudioObjectGetPropertyData(AudioObjectID(kAudioObjectSystemObject), &addr, 0, nil, &size, &ids) == noErr else {
            return []
        }
        var results: [MacAudioOutputDevice] = []
        for id in ids {
            var outAddr = AudioObjectPropertyAddress(
                mSelector: kAudioDevicePropertyStreamConfiguration,
                mScope: kAudioDevicePropertyScopeOutput,
                mElement: kAudioObjectPropertyElementMain
            )
            var outSize: UInt32 = 0
            guard AudioObjectGetPropertyDataSize(id, &outAddr, 0, nil, &outSize) == noErr, outSize > 0 else { continue }
            let bufListRaw = UnsafeMutableRawPointer.allocate(byteCount: Int(outSize), alignment: MemoryLayout<AudioBufferList>.alignment)
            defer { bufListRaw.deallocate() }
            if AudioObjectGetPropertyData(id, &outAddr, 0, nil, &outSize, bufListRaw) == noErr {
                let abl = bufListRaw.assumingMemoryBound(to: AudioBufferList.self)
                let bufs = UnsafeMutableAudioBufferListPointer(abl)
                let channels = bufs.reduce(0) { $0 + Int($1.mNumberChannels) }
                if channels <= 0 { continue }
            }
            var nameAddr = AudioObjectPropertyAddress(
                mSelector: kAudioDevicePropertyDeviceNameCFString,
                mScope: kAudioObjectPropertyScopeGlobal,
                mElement: kAudioObjectPropertyElementMain
            )
            var cfName: CFString = "" as CFString
            var nameSize = UInt32(MemoryLayout<CFString?>.size)
            let status = withUnsafeMutablePointer(to: &cfName) { ptr in
                AudioObjectGetPropertyData(id, &nameAddr, 0, nil, &nameSize, ptr)
            }
            if status == noErr {
                results.append(MacAudioOutputDevice(id: id, name: cfName as String))
            }
        }
        return results
    }
}

@MainActor
final class PhoneMediaClient: ObservableObject {
    @Published var phoneCameraImage: NSImage?
    @Published var phoneCameraActive: Bool = false
    @Published var phoneMicActive: Bool = false
    @Published var isRecordingMic: Bool = false
    @Published var outputDevices: [MacAudioOutputDevice] = []
    @Published var selectedOutputDeviceId: AudioDeviceID = 0 {
        didSet {
            if phoneMicActive && oldValue != selectedOutputDeviceId {
                startPhoneMicStream()
            }
        }
    }
    @Published var mediaStatusMessage: String?

    var onCameraFrame: ((Data) -> Void)?
    private var keepCameraAlive = false
    private var keepMicAlive = false
    private var lastJpegData: Data?
    private var camTask: Task<Void, Never>?
    private var micTask: Task<Void, Never>?
    private var audioEngine: AVAudioEngine?
    private var playerNode: AVAudioPlayerNode?
    private var wavHandle: FileHandle?
    private var wavBytesWritten: UInt32 = 0
    private var wavUrl: URL?

    private let session: URLSession = {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.connectionProxyDictionary = [:]
        return URLSession(configuration: cfg)
    }()

    func refreshAudioDevices() {
        outputDevices = MacAudioDeviceHelper.outputDevices()
        if selectedOutputDeviceId == 0, let first = outputDevices.first {
            selectedOutputDeviceId = first.id
        }
    }

    private func loadTokenAndHost() -> (host: String, port: Int, token: String)? {
        let cfgUrl = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".airbridge/config.json")
        guard let data = try? Data(contentsOf: cfgUrl),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let host = obj["host"] as? String, !host.isEmpty,
              let tok = obj["token"] as? String, !tok.isEmpty else {
            return nil
        }
        return (host, (obj["port"] as? Int) ?? 8787, tok)
    }

    func startPhoneCameraStream() {
        camTask?.cancel()
        camTask = nil
        keepCameraAlive = true
        guard let cfg = loadTokenAndHost(),
              let url = URL(string: "http://\(cfg.host):\(cfg.port)/api/v1/continuity/camera/stream") else {
            mediaStatusMessage = "Phone not connected"
            return
        }
        phoneCameraActive = true
        mediaStatusMessage = nil
        camTask = Task { [weak self] in
            guard let self else { return }
            while !Task.isCancelled && self.keepCameraAlive {
                guard let latestCfg = await MainActor.run(body: { self.loadTokenAndHost() }),
                      let streamUrl = URL(string: "http://\(latestCfg.host):\(latestCfg.port)/api/v1/continuity/camera/stream") else {
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    continue
                }
                var req = URLRequest(url: streamUrl)
                req.setValue(latestCfg.token, forHTTPHeaderField: "X-AirBridge-Token")
                req.timeoutInterval = 300
                do {
                    let (bytes, _) = try await self.session.bytes(for: req)
                    var iter = bytes.makeAsyncIterator()
                    while !Task.isCancelled && self.keepCameraAlive {
                        var contentLen = -1
                        var sawHeader = false
                        while !Task.isCancelled && self.keepCameraAlive {
                            guard let line = try await Self.readLine(&iter) else { throw URLError(.networkConnectionLost) }
                            if line.isEmpty {
                                if sawHeader { break }
                                continue
                            }
                            sawHeader = true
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
                                self.lastJpegData = frame
                                self.phoneCameraImage = img
                                self.onCameraFrame?(frame)
                            }
                        }
                    }
                } catch {
                    try? await Task.sleep(nanoseconds: 850_000_000)
                }
            }
            if !Task.isCancelled {
                await MainActor.run {
                    self.phoneCameraActive = false
                }
            }
        }
        _ = url
    }

    func stopPhoneCameraStream() {
        keepCameraAlive = false
        camTask?.cancel()
        camTask = nil
        phoneCameraActive = false
        phoneCameraImage = nil
    }

    func snapPhoneCameraToClipboard() {
        guard let data = lastJpegData, let img = NSImage(data: data) else { return }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.writeObjects([img])
        let dest = FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Desktop/S25-Cam-\(Int(Date().timeIntervalSince1970)).jpg")
        try? data.write(to: dest)
        mediaStatusMessage = "Snapshot copied & saved to Desktop"
    }

    func startPhoneMicStream() {
        micTask?.cancel()
        micTask = nil
        playerNode?.stop()
        audioEngine?.stop()
        playerNode = nil
        audioEngine = nil
        keepMicAlive = true
        refreshAudioDevices()
        guard let cfg = loadTokenAndHost(),
              let _ = URL(string: "http://\(cfg.host):\(cfg.port)/api/v1/continuity/mic/stream") else {
            mediaStatusMessage = "Phone not connected"
            return
        }

        let engine = AVAudioEngine()
        let node = AVAudioPlayerNode()
        engine.attach(node)
        guard let srcFmt = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 48000, channels: 1, interleaved: true),
              let floatFmt = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: 48000, channels: 1, interleaved: false) else { return }

        if selectedOutputDeviceId != 0, let au = engine.outputNode.audioUnit {
            var devId = selectedOutputDeviceId
            AudioUnitSetProperty(au, kAudioOutputUnitProperty_CurrentDevice, kAudioUnitScope_Global, 0, &devId, UInt32(MemoryLayout<AudioDeviceID>.size))
        }
        engine.connect(node, to: engine.mainMixerNode, format: floatFmt)
        do {
            try engine.start()
            node.play()
        } catch {
            mediaStatusMessage = "Audio engine error: \(error.localizedDescription)"
            return
        }

        audioEngine = engine
        playerNode = node
        phoneMicActive = true

        micTask = Task { [weak self] in
            guard let self else { return }
            while !Task.isCancelled && self.keepMicAlive {
                guard let latestCfg = await MainActor.run(body: { self.loadTokenAndHost() }),
                      let url = URL(string: "http://\(latestCfg.host):\(latestCfg.port)/api/v1/continuity/mic/stream") else {
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                    continue
                }
                var req = URLRequest(url: url)
                req.setValue(latestCfg.token, forHTTPHeaderField: "X-AirBridge-Token")
                req.timeoutInterval = 300
                do {
                    let (bytes, _) = try await self.session.bytes(for: req)
                    var iter = bytes.makeAsyncIterator()
                    var pcmBuf = Data(capacity: 3840)
                    while !Task.isCancelled && self.keepMicAlive {
                        guard let b = try await iter.next() else { break }
                        pcmBuf.append(b)
                        if pcmBuf.count >= 1920 {
                            let chunk = pcmBuf
                            pcmBuf.removeAll(keepingCapacity: true)
                            self.enqueuePcmChunk(chunk, srcFmt: srcFmt, floatFmt: floatFmt, node: node)
                        }
                    }
                } catch {
                    try? await Task.sleep(nanoseconds: 850_000_000)
                }
            }
            if !Task.isCancelled {
                await MainActor.run { self.stopPhoneMicStream() }
            }
        }
    }

    private func enqueuePcmChunk(_ chunk: Data, srcFmt: AVAudioFormat, floatFmt: AVAudioFormat, node: AVAudioPlayerNode) {
        if isRecordingMic, let handle = wavHandle {
            try? handle.write(contentsOf: chunk)
            wavBytesWritten &+= UInt32(chunk.count)
        }
        let frameCount = AVAudioFrameCount(chunk.count / 2)
        guard frameCount > 0, let buf = AVAudioPCMBuffer(pcmFormat: floatFmt, frameCapacity: frameCount) else { return }
        buf.frameLength = frameCount
        if let dst = buf.floatChannelData?[0] {
            chunk.withUnsafeBytes { raw in
                let samples = raw.bindMemory(to: Int16.self)
                for i in 0..<Int(frameCount) {
                    dst[i] = Float(samples[i]) / 32768.0
                }
            }
        }
        node.scheduleBuffer(buf, completionHandler: nil)
    }

    func stopPhoneMicStream() {
        keepMicAlive = false
        stopWavRecording()
        micTask?.cancel()
        micTask = nil
        playerNode?.stop()
        audioEngine?.stop()
        playerNode = nil
        audioEngine = nil
        phoneMicActive = false
    }

    func toggleWavRecording() {
        if isRecordingMic {
            stopWavRecording()
            return
        }
        let url = FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Desktop/S25-Mic-\(Int(Date().timeIntervalSince1970)).wav")
        let hdr = Self.makeWavHeader(dataSize: 0, sampleRate: 48000, channels: 1, bitsPerSample: 16)
        FileManager.default.createFile(atPath: url.path, contents: hdr)
        guard let h = try? FileHandle(forUpdating: url) else { return }
        _ = try? h.seekToEnd()
        wavHandle = h
        wavUrl = url
        wavBytesWritten = 0
        isRecordingMic = true
        mediaStatusMessage = "Recording S25 Mic -> Desktop"
    }

    private func stopWavRecording() {
        guard isRecordingMic else { return }
        isRecordingMic = false
        if let h = wavHandle {
            try? h.seek(toOffset: 0)
            try? h.write(contentsOf: Self.makeWavHeader(dataSize: wavBytesWritten, sampleRate: 48000, channels: 1, bitsPerSample: 16))
            try? h.close()
        }
        wavHandle = nil
        if let u = wavUrl {
            mediaStatusMessage = "Saved \(u.lastPathComponent)"
        }
        wavUrl = nil
    }

    private static func makeWavHeader(dataSize: UInt32, sampleRate: UInt32, channels: UInt16, bitsPerSample: UInt16) -> Data {
        var d = Data()
        let byteRate = sampleRate * UInt32(channels) * UInt32(bitsPerSample / 8)
        let blockAlign = channels * (bitsPerSample / 8)
        func appendLE<T: FixedWidthInteger>(_ v: T) {
            var le = v.littleEndian
            d.append(Data(bytes: &le, count: MemoryLayout<T>.size))
        }
        d.append(contentsOf: "RIFF".utf8)
        appendLE(UInt32(36) &+ dataSize)
        d.append(contentsOf: "WAVEfmt ".utf8)
        appendLE(UInt32(16))
        appendLE(UInt16(1))
        appendLE(channels)
        appendLE(sampleRate)
        appendLE(byteRate)
        appendLE(blockAlign)
        appendLE(bitsPerSample)
        d.append(contentsOf: "data".utf8)
        appendLE(dataSize)
        return d
    }

    private static func readLine(_ iter: inout URLSession.AsyncBytes.AsyncIterator) async throws -> String? {
        var bytes: [UInt8] = []
        while let b = try await iter.next() {
            if b == 10 { // \n
                if bytes.last == 13 { bytes.removeLast() }
                return String(bytes: bytes, encoding: .isoLatin1)
            }
            bytes.append(b)
            if bytes.count > 4096 { break }
        }
        return bytes.isEmpty ? nil : String(bytes: bytes, encoding: .isoLatin1)
    }
}
