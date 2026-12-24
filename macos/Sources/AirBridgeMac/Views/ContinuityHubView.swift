import AppKit
import SwiftUI
import UniformTypeIdentifiers

struct ContinuityHubView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                CrossDeviceMediaStudioPanel(vm: vm, phoneMedia: vm.phoneMedia)

                HStack(alignment: .top, spacing: 14) {
                    // Left Column: Notifications + Media
                    VStack(spacing: 14) {
                        // Now Playing / Media Continuity
                        GlassPanel {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    Label("Media Continuity", systemImage: "music.note")
                                        .font(.system(size: 14, weight: .semibold))
                                    Spacer()
                                    if let app = vm.continuity.mediaState.appName, !app.isEmpty {
                                        Text(app)
                                            .font(.system(size: 11))
                                            .foregroundStyle(ObsGlass.textSecondary)
                                    }
                                }

                                let media = vm.continuity.mediaState
                                if media.title.isEmpty {
                                    Text("No active media playing on Galaxy S25")
                                        .font(.system(size: 12))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                } else {
                                    HStack(spacing: 12) {
                                        if let b64 = media.artBase64, !b64.isEmpty,
                                           let data = Data(base64Encoded: b64),
                                           let img = NSImage(data: data) {
                                            Image(nsImage: img)
                                                .resizable()
                                                .aspectRatio(contentMode: .fill)
                                                .frame(width: 44, height: 44)
                                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                        } else {
                                            RoundedRectangle(cornerRadius: 8)
                                                .fill(ObsGlass.surfaceElevated)
                                                .frame(width: 44, height: 44)
                                                .overlay(Image(systemName: "waveform").foregroundStyle(ObsGlass.accent))
                                        }

                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(media.title)
                                                .font(.system(size: 13, weight: .semibold))
                                                .lineLimit(1)
                                            Text(media.artist.isEmpty ? (media.album ?? "Galaxy S25") : media.artist)
                                                .font(.system(size: 12))
                                                .foregroundStyle(ObsGlass.textSecondary)
                                                .lineLimit(1)
                                        }
                                        Spacer()
                                    }

                                    HStack(spacing: 10) {
                                        GlassIconButton(systemName: "backward.fill") { vm.mediaControl("previous") }
                                            .accessibilityLabel("Previous track")
                                        GlassIconButton(systemName: media.isPlaying ? "pause.fill" : "play.fill") { vm.mediaControl("play_pause") }
                                            .accessibilityLabel(media.isPlaying ? "Pause media" : "Play media")
                                        GlassIconButton(systemName: "forward.fill") { vm.mediaControl("next") }
                                            .accessibilityLabel("Next track")
                                        Spacer()
                                        GlassIconButton(systemName: "speaker.wave.1") { vm.mediaControl("vol_down") }
                                            .accessibilityLabel("Phone volume down")
                                        GlassIconButton(systemName: "speaker.wave.3") { vm.mediaControl("vol_up") }
                                            .accessibilityLabel("Phone volume up")
                                    }
                                }
                            }
                        }

                        // Live Shared Scratchpad Note (Mac ↔ Galaxy S25)
                        GlassPanel {
                            VStack(alignment: .leading, spacing: 8) {
                                HStack {
                                    Label("Shared Note (Mac ↔ S25)", systemImage: "note.text")
                                        .font(.system(size: 14, weight: .semibold))
                                    Spacer()
                                    if let fb = vm.noteFeedback {
                                        Text(fb)
                                            .font(.system(size: 10, weight: .medium))
                                            .foregroundStyle(ObsGlass.live)
                                    }
                                    GlassActionButton(title: "Sync Note", icon: "arrow.triangle.2.circlepath", primary: true) {
                                        vm.saveSharedNote()
                                    }
                                }
                                TextEditor(text: $vm.sharedNoteDraft)
                                    .font(.system(size: 12))
                                    .scrollContentBackground(.hidden)
                                    .padding(8)
                                    .frame(minHeight: 74, maxHeight: 116)
                                    .background(Color.black.opacity(0.28), in: RoundedRectangle(cornerRadius: 8))
                                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(ObsGlass.hairline, lineWidth: 1))
                                if let note = vm.continuity.sharedNote, note.tsMs > 0 {
                                    Text("Last synced from \(note.origin.uppercased())")
                                        .font(.system(size: 10))
                                        .foregroundStyle(ObsGlass.textMuted)
                                }
                            }
                        }

                        // Live Notifications Feed with Inline Reply
                        GlassPanel {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    Label("Phone Notifications (\(vm.continuity.notifications.count))", systemImage: "bell.badge")
                                        .font(.system(size: 14, weight: .semibold))
                                    Spacer()
                                    GlassActionButton(title: "Refresh", icon: "arrow.clockwise", primary: false) {
                                        vm.refreshContinuityState()
                                    }
                                }
                                Rectangle().fill(ObsGlass.divider).frame(height: 1)

                                if vm.continuity.notifications.isEmpty {
                                    Text("No active notifications. Enable Notification Access inside AirBridge on your S25 to mirror alerts and reply from Mac.")
                                        .font(.system(size: 12))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                        .padding(.vertical, 8)
                                } else {
                                    VStack(spacing: 10) {
                                        ForEach(vm.continuity.notifications) { notif in
                                            NotificationRowView(
                                                notif: notif,
                                                replyText: Binding(
                                                    get: { vm.replyDrafts[notif.key] ?? "" },
                                                    set: { vm.replyDrafts[notif.key] = $0 }
                                                ),
                                                onReply: { actionIdx in
                                                    let txt = vm.replyDrafts[notif.key] ?? ""
                                                    guard !txt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
                                                    vm.replyToNotification(key: notif.key, actionIndex: actionIdx, replyText: txt)
                                                    vm.replyDrafts[notif.key] = ""
                                                },
                                                onAction: { actionIdx in
                                                    vm.replyToNotification(key: notif.key, actionIndex: actionIdx, replyText: nil)
                                                },
                                                onDismiss: { vm.dismissNotification(key: notif.key) },
                                                onMuteApp: { vm.toggleMutePackage(notif.pkg, muted: true) }
                                            )
                                            Rectangle().fill(ObsGlass.divider).frame(height: 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    .frame(maxWidth: .infinity)

                    // Right Column: Universal Clipboard + Handoff + Continuity Camera + Mirror
                    VStack(spacing: 14) {
                        // Universal Clipboard
                        GlassPanel {
                            VStack(alignment: .leading, spacing: 10) {
                                HStack {
                                    Label("Universal Clipboard", systemImage: "doc.on.clipboard")
                                        .font(.system(size: 14, weight: .semibold))
                                    Spacer()
                                    GlassActionButton(title: "Push Mac Clip", icon: "arrow.up.circle", primary: true) {
                                        vm.sendCurrentMacClipboardNow()
                                    }
                                }

                                if let clip = vm.continuity.clipboard {
                                    VStack(alignment: .leading, spacing: 6) {
                                        Text("\(clip.origin.uppercased()) · \(clip.kind.uppercased())")
                                            .font(.system(size: 10, weight: .semibold))
                                            .foregroundStyle(ObsGlass.accent)
                                        if clip.kind == "image", !clip.imageBase64.isEmpty,
                                           let data = Data(base64Encoded: clip.imageBase64),
                                           let img = NSImage(data: data) {
                                            Image(nsImage: img)
                                                .resizable()
                                                .aspectRatio(contentMode: .fit)
                                                .frame(maxHeight: 110)
                                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                        } else {
                                            Text(clip.text)
                                                .font(.system(size: 12))
                                                .foregroundStyle(ObsGlass.textPrimary)
                                                .lineLimit(4)
                                                .padding(10)
                                                .frame(maxWidth: .infinity, alignment: .leading)
                                                .background(Color.black.opacity(0.28), in: RoundedRectangle(cornerRadius: 8))
                                        }
                                    }
                                } else {
                                    Text("Copy anything on Mac (Cmd+C) or S25 to sync seamlessly.")
                                        .font(.system(size: 12))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                }

                                if !vm.continuity.clipboardHistory.isEmpty {
                                    Rectangle().fill(ObsGlass.divider).frame(height: 1)
                                    Text("Recent Clipboard History")
                                        .font(.system(size: 11, weight: .medium))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                    VStack(spacing: 4) {
                                        ForEach(vm.continuity.clipboardHistory.prefix(5)) { item in
                                            HStack {
                                                Text(item.kind == "image" ? "[Image · \(item.mime)]" : item.text)
                                                    .font(.system(size: 11))
                                                    .foregroundStyle(ObsGlass.textPrimary)
                                                    .lineLimit(1)
                                                Spacer()
                                                Text(item.origin)
                                                    .font(.system(size: 10))
                                                    .foregroundStyle(ObsGlass.textMuted)
                                                Button("Copy") { vm.copyClipboardItemToMac(item) }
                                                    .buttonStyle(.link)
                                                    .font(.system(size: 11))
                                                    .foregroundStyle(ObsGlass.accent)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Handoff, Camera & Mirror
                        GlassPanel {
                            VStack(alignment: .leading, spacing: 10) {
                                Label("Handoff, Mirror & Camera", systemImage: "iphone.and.arrow.forward")
                                    .font(.system(size: 14, weight: .semibold))

                                HStack(spacing: 8) {
                                    TextField("URL or note to open on Galaxy S25...", text: $vm.handoffInput)
                                        .textFieldStyle(.plain)
                                        .font(.system(size: 12))
                                        .padding(.horizontal, 10)
                                        .padding(.vertical, 7)
                                        .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                                        .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(ObsGlass.hairline, lineWidth: 1))
                                    GlassActionButton(title: "Send", icon: "paperplane.fill", primary: true, disabled: vm.handoffInput.trimmingCharacters(in: .whitespaces).isEmpty) {
                                        let val = vm.handoffInput.trimmingCharacters(in: .whitespacesAndNewlines)
                                        if val.hasPrefix("http://") || val.hasPrefix("https://") {
                                            vm.sendHandoff(url: val)
                                        } else {
                                            vm.sendHandoff(url: "", text: val)
                                        }
                                        vm.handoffInput = ""
                                    }
                                    GlassActionButton(title: "Active Tab", icon: "safari", primary: false) {
                                        vm.handoffActiveBrowserTab()
                                    }
                                }

                                if let h = vm.continuity.lastHandoff {
                                    HStack {
                                        Text("Last Handoff (\(h.origin)): \(h.url?.isEmpty == false ? h.url! : (h.filePath ?? h.text ?? ""))")
                                            .font(.system(size: 11))
                                            .foregroundStyle(ObsGlass.textSecondary)
                                            .lineLimit(1)
                                        Spacer()
                                        if let url = h.url, !url.isEmpty, let u = URL(string: url) {
                                            Button("Open") { NSWorkspace.shared.open(u) }
                                                .buttonStyle(.link)
                                                .font(.system(size: 11))
                                                .foregroundStyle(ObsGlass.accent)
                                        }
                                    }
                                }

                                Rectangle().fill(ObsGlass.divider).frame(height: 1)

                                HStack(spacing: 8) {
                                    let phoneDisconnected = vm.status?.paused == true || vm.status?.phone == nil
                                    GlassActionButton(
                                        title: "Mirror S25 + Touch",
                                        icon: "iphone.gen3.radiowaves.left.and.right",
                                        primary: true,
                                        disabled: phoneDisconnected
                                    ) {
                                        vm.openWirelessMirror()
                                    }
                                    GlassActionButton(
                                        title: vm.s25CameraRequested ? "Stop S25 Webcam" : "S25 Webcam",
                                        icon: "video",
                                        primary: false,
                                        disabled: phoneDisconnected
                                    ) {
                                        vm.toggleS25Camera()
                                    }
                                    GlassActionButton(title: "Take Photo", icon: "camera", primary: false, disabled: phoneDisconnected) {
                                        vm.captureFromPhone(mode: "photo")
                                    }
                                    GlassActionButton(title: "Scan Doc", icon: "doc.viewfinder", primary: false, disabled: phoneDisconnected) {
                                        vm.captureFromPhone(mode: "document")
                                    }
                                }
                                if let fb = vm.mirrorFeedback {
                                    Text(fb)
                                        .font(.system(size: 11))
                                        .foregroundStyle(ObsGlass.paused)
                                } else {
                                    Text("Screen Mirror, Touch Control, Camera & Mic all run over Wi-Fi — no USB debugging required.")
                                        .font(.system(size: 11))
                                        .foregroundStyle(ObsGlass.textMuted)
                                }
                            }
                        }

                        // AirDrop Drag & Drop Zone
                        GlassPanel {
                            VStack(spacing: 6) {
                                Image(systemName: "arrow.down.doc")
                                    .font(.system(size: 20))
                                    .foregroundStyle(vm.isDropTargeted ? ObsGlass.live : ObsGlass.accent)
                                Text("Drop files here to AirDrop to Galaxy S25 (/AirBridgeDrop)")
                                    .font(.system(size: 12, weight: .medium))
                                    .foregroundStyle(ObsGlass.textPrimary)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(.vertical, 10)
                            .overlay(
                                RoundedRectangle(cornerRadius: 10)
                                    .strokeBorder(
                                        vm.isDropTargeted ? ObsGlass.live : ObsGlass.hairline,
                                        style: StrokeStyle(lineWidth: 1, dash: [5, 4])
                                    )
                            )
                            .onDrop(of: [.fileURL], isTargeted: $vm.isDropTargeted) { providers in
                                var urls: [URL] = []
                                let group = DispatchGroup()
                                for p in providers {
                                    group.enter()
                                    _ = p.loadObject(ofClass: URL.self) { url, _ in
                                        if let url { DispatchQueue.main.async { urls.append(url) } }
                                        group.leave()
                                    }
                                }
                                group.notify(queue: .main) { vm.uploadDroppedUrls(urls) }
                                return true
                            }
                        }
                    }
                    .frame(maxWidth: .infinity)
                }

                RecentPhotosPanel(vm: vm)
            }
            .padding(22)
        }
    }
}

private struct NotificationRowView: View {
    let notif: PhoneNotificationDTO
    @Binding var replyText: String
    let onReply: (Int) -> Void
    let onAction: (Int) -> Void
    let onDismiss: () -> Void
    let onMuteApp: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 8) {
                if let b64 = notif.appIconBase64, !b64.isEmpty,
                   let data = Data(base64Encoded: b64),
                   let img = NSImage(data: data) {
                    Image(nsImage: img)
                        .resizable()
                        .frame(width: 20, height: 20)
                        .clipShape(RoundedRectangle(cornerRadius: 5))
                } else {
                    Image(systemName: "app.badge")
                        .foregroundStyle(ObsGlass.accent)
                }
                Text(notif.appName)
                    .font(.system(size: 11, weight: .semibold))
                    .foregroundStyle(ObsGlass.accent)
                Spacer()
                Button("Mute App", action: onMuteApp)
                    .buttonStyle(.plain)
                    .font(.system(size: 10))
                    .foregroundStyle(ObsGlass.textMuted)
                GlassIconButton(systemName: "xmark", action: onDismiss)
            }
            if !notif.title.isEmpty {
                Text(notif.title)
                    .font(.system(size: 13, weight: .semibold))
            }
            let bodyTxt = (notif.bigText?.isEmpty == false ? notif.bigText! : notif.text)
            if !bodyTxt.isEmpty {
                Text(bodyTxt)
                    .font(.system(size: 12))
                    .foregroundStyle(ObsGlass.textSecondary)
                    .lineLimit(4)
            }
            if let replyAct = notif.actions.first(where: { $0.hasRemoteInput }) {
                HStack(spacing: 6) {
                    TextField("Reply via \(notif.appName)...", text: $replyText)
                        .textFieldStyle(.plain)
                        .font(.system(size: 12))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .background(Color.black.opacity(0.30), in: RoundedRectangle(cornerRadius: 7))
                        .onSubmit { onReply(replyAct.index) }
                    GlassActionButton(title: "Reply", icon: "arrowshape.turn.up.left.fill", primary: true) {
                        onReply(replyAct.index)
                    }
                }
            } else if !notif.actions.isEmpty {
                HStack(spacing: 6) {
                    ForEach(notif.actions.prefix(3)) { act in
                        GlassActionButton(title: act.title, icon: nil, primary: false) {
                            onAction(act.index)
                        }
                    }
                }
            }
        }
    }
}

private struct CrossDeviceMediaStudioPanel: View {
    @ObservedObject var vm: BridgeViewModel
    @ObservedObject var phoneMedia: PhoneMediaClient

    var body: some View {
        GlassPanel {
            VStack(alignment: .leading, spacing: 12) {
                HStack {
                    Label("Display, Camera & Microphone Bridge", systemImage: "video.and.waveform")
                        .font(.system(size: 14, weight: .semibold))
                    Spacer()
                    GlassIconButton(systemName: "arrow.clockwise", label: "Refresh hardware permissions") { vm.refreshMacMediaPerms() }
                }

                // Mac Host & System-Wide Virtual Hardware Readiness
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        MacPermPill(title: "Mac Screen Share", granted: vm.macMediaPerms.screenRecording) {
                            MacMediaPermissionHelper.requestScreenRecording()
                        }
                        MacPermPill(title: "Touch Control", granted: vm.macMediaPerms.accessibility) {
                            MacMediaPermissionHelper.requestAccessibility()
                        }
                        MacPermPill(title: "Mac Camera", granted: vm.macMediaPerms.camera) {
                            MacMediaPermissionHelper.requestCamera()
                        }
                        MacPermPill(title: "Mac Mic", granted: vm.macMediaPerms.microphone) {
                            MacMediaPermissionHelper.requestMicrophone()
                        }
                        MacPermPill(
                            title: vm.obsCamState == .ready ? "External Cam Ready" : "Approve OBS Cam Ext",
                            granted: vm.obsCamState == .ready
                        ) {
                            if vm.obsCamState == .ready {
                                vm.refreshMacMediaPerms()
                            } else {
                                ObsAndAudioBridge.openCameraExtensionsSettings()
                            }
                        }
                        let virtualMicReady = ObsAndAudioBridge.findVirtualMicBus(in: phoneMedia.outputDevices) != nil
                        MacPermPill(
                            title: virtualMicReady ? "Virtual Mic Ready" : "Install Virtual Mic",
                            granted: virtualMicReady
                        ) {
                            vm.routeS25MicToVirtualBus()
                        }
                    }
                }

                Rectangle().fill(ObsGlass.divider).frame(height: 1)

                HStack(alignment: .top, spacing: 14) {
                    // Left: Live S25 Camera Feed
                    VStack(alignment: .leading, spacing: 8) {
                        ZStack {
                            RoundedRectangle(cornerRadius: 10)
                                .fill(Color.black.opacity(0.45))
                                .frame(width: 280, height: 168)
                            if let img = phoneMedia.phoneCameraImage {
                                Image(nsImage: img)
                                    .resizable()
                                    .aspectRatio(contentMode: .fit)
                                    .frame(width: 280, height: 168)
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                            } else {
                                VStack(spacing: 6) {
                                    Image(systemName: "camera.viewfinder")
                                        .font(.system(size: 24))
                                        .foregroundStyle(ObsGlass.textMuted)
                                    Text(vm.s25CameraRequested ? "Waiting for S25 camera stream..." : "S25 Live Camera off")
                                        .font(.system(size: 11))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                }
                            }
                        }
                        HStack(spacing: 6) {
                            GlassActionButton(
                                title: vm.s25CameraRequested ? "Stop Cam" : "Use S25 Cam",
                                icon: "video.fill",
                                primary: !vm.s25CameraRequested
                            ) {
                                vm.toggleS25Camera()
                            }
                            GlassActionButton(title: "Flip (\(vm.s25CameraFacing))", icon: "arrow.triangle.2.circlepath.camera", primary: false) {
                                vm.flipS25Camera()
                            }
                            if vm.s25CameraFacing == "back" {
                                GlassIconButton(systemName: vm.s25Torch ? "flashlight.on.fill" : "flashlight.off.fill") {
                                    vm.toggleS25Torch()
                                }
                                .accessibilityLabel(vm.s25Torch ? "Turn off S25 flashlight" : "Turn on S25 flashlight")
                            }
                            if phoneMedia.phoneCameraImage != nil {
                                GlassIconButton(systemName: "camera.shutter.button") {
                                    phoneMedia.snapPhoneCameraToClipboard()
                                }
                                .accessibilityLabel("Save S25 camera snapshot to clipboard and Desktop")
                            }
                        }
                        HStack(spacing: 6) {
                            Text("Zoom")
                                .font(.system(size: 11, weight: .medium))
                                .foregroundStyle(ObsGlass.textSecondary)
                            ForEach([1.0, 2.0, 3.0], id: \.self) { level in
                                let active = abs(vm.s25Zoom - level) < 0.05
                                Button("\(Int(level))x") { vm.setS25Zoom(level) }
                                    .buttonStyle(.plain)
                                    .font(.system(size: 11, weight: .semibold))
                                    .monospacedDigit()
                                    .foregroundStyle(active ? ObsGlass.accentText : ObsGlass.textPrimary)
                                    .padding(.horizontal, 9)
                                    .padding(.vertical, 3)
                                    .background(active ? ObsGlass.accent : ObsGlass.surfaceElevated, in: Capsule())
                                    .overlay(Capsule().strokeBorder(ObsGlass.hairline, lineWidth: 1))
                            }
                        }
                    }

                    // Right: Cross-Device Mic Routing + Virtual Webcam Feed + Display Mirror
                    VStack(alignment: .leading, spacing: 10) {
                        Text("S25 Microphone → Mac Audio")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(ObsGlass.textSecondary)

                        HStack(spacing: 8) {
                            GlassActionButton(
                                title: vm.s25MicRequested ? "Stop S25 Mic" : "Use S25 Mic",
                                icon: vm.s25MicRequested ? "mic.slash.fill" : "mic.fill",
                                primary: !vm.s25MicRequested
                            ) {
                                vm.toggleS25Mic()
                            }
                            GlassActionButton(
                                title: phoneMedia.isRecordingMic ? "Stop Rec" : "Record WAV",
                                icon: "record.circle",
                                primary: false,
                                disabled: !phoneMedia.phoneMicActive
                            ) {
                                phoneMedia.toggleWavRecording()
                            }
                            if phoneMedia.outputDevices.isEmpty {
                                Text("No Mac output devices")
                                    .font(.system(size: 11))
                                    .foregroundStyle(ObsGlass.textMuted)
                            } else {
                                Picker("Output", selection: $phoneMedia.selectedOutputDeviceId) {
                                    ForEach(phoneMedia.outputDevices) { dev in
                                        Text(dev.name).tag(dev.id)
                                    }
                                }
                                .frame(maxWidth: 210)
                            }
                        }

                        HStack(spacing: 8) {
                            if let virtualBus = ObsAndAudioBridge.findVirtualMicBus(in: phoneMedia.outputDevices) {
                                GlassActionButton(
                                    title: "Route → \(virtualBus.name)",
                                    icon: "waveform.path.ecg",
                                    primary: false
                                ) {
                                    vm.routeS25MicToVirtualBus()
                                }
                            } else {
                                GlassActionButton(
                                    title: "Install Virtual Mic (BlackHole 2ch)",
                                    icon: "arrow.down.circle",
                                    primary: false
                                ) {
                                    vm.routeS25MicToVirtualBus()
                                }
                            }
                        }

                        Rectangle().fill(ObsGlass.divider).frame(height: 1)

                        Text("Virtual Feed & Screen Mirroring")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(ObsGlass.textSecondary)

                        HStack(spacing: 8) {
                            GlassActionButton(
                                title: vm.obsVirtualCamRunning ? "Stop External Cam" : "Use Everywhere (OBS Cam)",
                                icon: vm.obsVirtualCamRunning ? "stop.circle.fill" : "web.camera",
                                primary: vm.obsCamState == .ready && !vm.obsVirtualCamRunning
                            ) {
                                vm.toggleObsExternalCam()
                            }
                            if vm.obsCamState == .waitingForUser || vm.obsCamState == .extensionUnknown {
                                GlassActionButton(title: "Approve OBS Ext", icon: "exclamationmark.shield.fill", primary: false) {
                                    ObsAndAudioBridge.openCameraExtensionsSettings()
                                }
                            }
                            GlassActionButton(title: "OBS Feed URL", icon: "link", primary: false) {
                                vm.copyObsVirtualFeedUrl()
                            }
                        }

                        HStack(spacing: 8) {
                            let phoneDisconnected = vm.status?.paused == true || vm.status?.phone == nil
                            GlassActionButton(
                                title: "Mirror S25 + Touch (Wi-Fi)",
                                icon: "iphone.gen3.radiowaves.left.and.right",
                                primary: true,
                                disabled: phoneDisconnected
                            ) {
                                vm.openWirelessMirror()
                            }
                            if vm.continuity.mirror?.mirrorReady == true {
                                GlassActionButton(
                                    title: "ADB Screen-Off",
                                    icon: "moon.fill",
                                    primary: false
                                ) {
                                    vm.launchMirror(mode: "display", turnScreenOff: true)
                                }
                            }
                        }

                        Text("On your Galaxy S25 → Continuity tab, tap \"Mirror Mac\", \"Extend Mac (2nd)\", \"View Mac Cam\", or \"Listen Mac Mic\" to use Mac hardware from your phone.")
                            .font(.system(size: 11))
                            .foregroundStyle(ObsGlass.textMuted)

                        if let msg = phoneMedia.mediaStatusMessage ?? vm.mirrorFeedback {
                            Text(msg)
                                .font(.system(size: 11))
                                .foregroundStyle(ObsGlass.accent)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
        .onAppear { vm.refreshMacMediaPerms() }
    }
}

private struct MacPermPill: View {
    let title: String
    let granted: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 5) {
                Circle()
                    .fill(granted ? ObsGlass.live : ObsGlass.paused)
                    .frame(width: 6, height: 6)
                Text(title)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(ObsGlass.textPrimary)
            }
            .padding(.horizontal, 9)
            .padding(.vertical, 4)
            .background(ObsGlass.surfaceElevated, in: Capsule())
            .overlay(Capsule().strokeBorder(ObsGlass.hairline, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(title): \(granted ? "Granted" : "Needs approval in System Settings")")
        .help(granted ? "\(title) permission granted" : "Click to allow \(title) in System Settings")
    }
}

private struct RecentPhotosPanel: View {
    @ObservedObject var vm: BridgeViewModel

    private let columns = [GridItem(.adaptive(minimum: 112, maximum: 132), spacing: 10)]

    var body: some View {
        GlassPanel {
            VStack(alignment: .leading, spacing: 10) {
                HStack {
                    Label("Recent Galaxy S25 Photos (\(vm.recentPhotos.count))", systemImage: "photo.on.rectangle.angled")
                        .font(.system(size: 14, weight: .semibold))
                        .monospacedDigit()
                    Spacer()
                    if vm.photosLoading {
                        ProgressView()
                            .controlSize(.small)
                    }
                    GlassActionButton(
                        title: "Load Photos",
                        icon: "arrow.clockwise",
                        primary: false,
                        disabled: vm.photosLoading || vm.status?.phone == nil
                    ) {
                        vm.loadRecentPhotos()
                    }
                }

                if let err = vm.photosError, !err.isEmpty {
                    Text(err)
                        .font(.system(size: 11))
                        .foregroundStyle(ObsGlass.paused)
                }

                if vm.recentPhotos.isEmpty {
                    Text(
                        vm.status?.phone == nil
                        ? "Connect your Galaxy S25 to browse and grab recent DCIM / Pictures shots over Wi-Fi."
                        : "Click Load Photos to browse the newest shots from DCIM / Pictures on your S25 without syncing your whole library."
                    )
                        .font(.system(size: 12))
                        .foregroundStyle(ObsGlass.textSecondary)
                } else {
                    LazyVGrid(columns: columns, spacing: 10) {
                        ForEach(vm.recentPhotos) { photo in
                            VStack(alignment: .leading, spacing: 5) {
                                ZStack {
                                    RoundedRectangle(cornerRadius: 8)
                                        .fill(Color.black.opacity(0.35))
                                    if let raw = Data(base64Encoded: photo.thumbBase64),
                                       let img = NSImage(data: raw) {
                                        GeometryReader { geo in
                                            Image(nsImage: img)
                                                .resizable()
                                                .aspectRatio(contentMode: .fill)
                                                .frame(width: geo.size.width, height: geo.size.height)
                                                .clipped()
                                        }
                                        .clipShape(RoundedRectangle(cornerRadius: 8))
                                    } else {
                                        Image(systemName: "photo")
                                            .foregroundStyle(ObsGlass.textMuted)
                                    }
                                }
                                .frame(height: 82)
                                .frame(maxWidth: .infinity)
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                Text(photo.name)
                                    .font(.system(size: 10, weight: .medium))
                                    .foregroundStyle(ObsGlass.textPrimary)
                                    .lineLimit(1)
                                HStack(spacing: 6) {
                                    GlassIconButton(systemName: "doc.on.clipboard") {
                                        vm.copyPhotoToClipboard(photo)
                                    }
                                    .accessibilityLabel("Copy \(photo.name) to clipboard")
                                    .help("Copy full photo to Mac clipboard")
                                    GlassIconButton(systemName: "square.and.arrow.down") {
                                        vm.savePhotoToDesktop(photo)
                                    }
                                    .accessibilityLabel("Save \(photo.name) to Desktop")
                                    .help("Save full photo to Desktop")
                                    Spacer()
                                    Text(formatByteCount(photo.size))
                                        .font(.system(size: 9))
                                        .monospacedDigit()
                                        .foregroundStyle(ObsGlass.textMuted)
                                }
                            }
                            .padding(6)
                            .background(ObsGlass.surfaceElevated, in: RoundedRectangle(cornerRadius: 10))
                            .overlay(RoundedRectangle(cornerRadius: 10).strokeBorder(ObsGlass.hairline, lineWidth: 1))
                        }
                    }
                }
            }
        }
    }
}
