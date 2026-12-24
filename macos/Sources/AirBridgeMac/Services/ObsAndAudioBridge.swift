import AppKit
import CoreAudio
import Foundation

enum ObsCamExtensionState: Equatable {
    case ready
    case waitingForUser
    case obsMissing
    case extensionUnknown
}

@MainActor
enum ObsAndAudioBridge {
    static let obsAppPath = "/Applications/OBS.app"
    static let obsExecutable = "/Applications/OBS.app/Contents/MacOS/OBS"
    static let sceneCollectionName = "AirBridge-S25-Cam"

    static func obsExtensionStatus() -> ObsCamExtensionState {
        guard FileManager.default.fileExists(atPath: obsAppPath) else { return .obsMissing }
        let proc = Process()
        let pipe = Pipe()
        proc.executableURL = URL(fileURLWithPath: "/usr/bin/systemextensionsctl")
        proc.arguments = ["list"]
        proc.standardOutput = pipe
        proc.standardError = FileHandle.nullDevice
        do {
            try proc.run()
            proc.waitUntilExit()
            let out = String(data: pipe.fileHandleForReading.readDataToEndOfFile(), encoding: .utf8) ?? ""
            for line in out.components(separatedBy: "\n") where line.contains("obs-studio.mac-camera-extension") {
                if line.contains("[activated enabled]") { return .ready }
                if line.contains("[activated waiting for user]") { return .waitingForUser }
            }
        } catch {
        }
        return .extensionUnknown
    }

    static func openCameraExtensionsSettings() {
        if let url = URL(string: "x-apple.systempreferences:com.apple.LoginItems-Settings.extension") {
            NSWorkspace.shared.open(url)
        } else if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security") {
            NSWorkspace.shared.open(url)
        }
    }

    static func isAirBridgeObsRunning() -> Bool {
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/usr/bin/pgrep")
        proc.arguments = ["-f", "--collection \(sceneCollectionName)"]
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        return (try? proc.run()) != nil && {
            proc.waitUntilExit()
            return proc.terminationStatus == 0
        }()
    }

    static func stopAirBridgeObs() {
        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/usr/bin/pkill")
        proc.arguments = ["-TERM", "-f", "--collection \(sceneCollectionName)"]
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        try? proc.run()
        proc.waitUntilExit()
    }

    static func launchObsVirtualCam(feedUrl: String = "http://127.0.0.1:8789/phone-cam.mjpg") -> (ok: Bool, message: String) {
        guard FileManager.default.isExecutableFile(atPath: obsExecutable) else {
            return (false, "OBS.app not found in /Applications")
        }

        let extState = obsExtensionStatus()
        if extState == .waitingForUser {
            openCameraExtensionsSettings()
            return (false, "Enable 'OBS Virtual Camera' once in System Settings -> Camera Extensions")
        }

        // Stop any stale AirBridge OBS helper first so settings & virtual cam start cleanly
        stopAirBridgeObs()

        let scenesDir = FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/Application Support/obs-studio/basic/scenes", isDirectory: true)
        try? FileManager.default.createDirectory(at: scenesDir, withIntermediateDirectories: true)
        let sceneFile = scenesDir.appendingPathComponent("\(sceneCollectionName).json")

        let sourceUuid = "a1b2c3d4-8789-4000-b000-airbridge0001"
        let sceneUuid = "a1b2c3d4-8789-4000-b000-airbridge0002"
        let sceneObj: [String: Any] = [
            "name": sceneCollectionName,
            "sources": [
                [
                    "name": "Galaxy S25 Camera",
                    "uuid": sourceUuid,
                    "id": "ffmpeg_source",
                    "versioned_id": "ffmpeg_source",
                    "settings": [
                        "is_local_file": false,
                        "input": feedUrl,
                        "input_format": "mpjpeg",
                        "buffering_mb": 0,
                        "hw_decode": true,
                        "reconnect_delay_sec": 1,
                        "restart_on_activate": true,
                        "clear_on_media_end": false,
                        "close_when_inactive": false
                    ],
                    "enabled": true,
                    "muted": true,
                    "volume": 0.0
                ],
                [
                    "name": "AirBridge S25 Webcam",
                    "uuid": sceneUuid,
                    "id": "scene",
                    "versioned_id": "scene",
                    "settings": [
                        "id_counter": 1,
                        "custom_size": false,
                        "items": [
                            [
                                "name": "Galaxy S25 Camera",
                                "source_uuid": sourceUuid,
                                "visible": true,
                                "locked": false,
                                "rot": 0.0,
                                "align": 5,
                                "bounds_type": 2,
                                "bounds_align": 0,
                                "bounds_crop": false,
                                "id": 1,
                                "pos": ["x": 0.0, "y": 0.0],
                                "scale": ["x": 1.0, "y": 1.0],
                                "bounds": ["x": 1920.0, "y": 1080.0]
                            ]
                        ]
                    ],
                    "enabled": true
                ]
            ],
            "groups": [],
            "scene_order": [["name": "AirBridge S25 Webcam"]],
            "current_scene": "AirBridge S25 Webcam",
            "current_program_scene": "AirBridge S25 Webcam",
            "virtual-camera": ["type2": 3]
        ]

        guard let jsonData = try? JSONSerialization.data(withJSONObject: sceneObj, options: [.prettyPrinted]) else {
            return (false, "Failed writing OBS scene collection")
        }
        do {
            try jsonData.write(to: sceneFile, options: .atomic)
        } catch {
            return (false, "Cannot write OBS scene: \(error.localizedDescription)")
        }

        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: obsExecutable)
        proc.arguments = [
            "--multi",
            "--collection", sceneCollectionName,
            "--startvirtualcam",
            "--minimize-to-tray",
            "--disable-shutdown-check",
            "--disable-missing-files-check"
        ]
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        do {
            try proc.run()
            return (true, "External Camera active — select 'OBS Virtual Camera' in Zoom, Meet, Chrome, FaceTime or Photo Booth")
        } catch {
            return (false, "Failed starting OBS: \(error.localizedDescription)")
        }
    }

    static func findVirtualMicBus(in devices: [MacAudioOutputDevice]) -> MacAudioOutputDevice? {
        let keywords = ["blackhole", "soundflower", "vb-cable", "loopback"]
        return devices.first { dev in
            let low = dev.name.lowercased()
            return keywords.contains { low.contains($0) }
        }
    }

    static func openBlackHoleInstallerInTerminal() {
        let airDir = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".airbridge", isDirectory: true)
        try? FileManager.default.createDirectory(at: airDir, withIntermediateDirectories: true)
        let cmdUrl = airDir.appendingPathComponent("install-virtual-mic.command")
        let script = """
        #!/usr/bin/env bash
        set -e
        echo "Installing BlackHole 2ch virtual microphone bus for AirBridge..."
        brew install --cask blackhole-2ch
        echo "Reloading CoreAudio so apps detect BlackHole 2ch immediately..."
        sudo killall coreaudiod || true
        echo "Done! Return to AirBridge and click Route -> BlackHole 2ch."
        read -n 1 -s -r -p "Press any key to close..."
        """
        try? script.write(to: cmdUrl, atomically: true, encoding: .utf8)
        try? FileManager.default.setAttributes([.posixPermissions: 0o755], ofItemAtPath: cmdUrl.path)
        NSWorkspace.shared.open(cmdUrl)
    }
}
