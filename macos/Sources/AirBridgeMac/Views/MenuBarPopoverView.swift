import SwiftUI

struct MenuBarPopoverView: View {
    @ObservedObject var vm: BridgeViewModel
    let onOpenMainWindow: () -> Void
    let onQuit: () -> Void

    private var phoneUnavailable: Bool {
        vm.isShuttingDown || vm.status?.paused == true || vm.status?.phone == nil
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(vm.status?.config.device_name ?? "Galaxy S25")
                        .font(.system(size: 14, weight: .semibold))
                    Text(
                        vm.isShuttingDown ? "Stopping services..." :
                        (vm.status?.paused == true ? "Stopped (0% background activity)" :
                        (vm.status?.phone != nil ? "Connected · \(vm.status?.phone?.ip ?? "")" : "Searching on Wi-Fi"))
                    )
                        .font(.system(size: 11))
                        .foregroundStyle(ObsGlass.textSecondary)
                }
                Spacer()
                if let p = vm.status?.phone {
                    HStack(spacing: 4) {
                        if p.batteryCharging {
                            Image(systemName: "bolt.fill")
                                .font(.system(size: 10))
                                .foregroundStyle(ObsGlass.live)
                        }
                        Text("\(p.batteryLevel)%")
                            .font(.system(size: 12, weight: .semibold).monospacedDigit())
                            .foregroundStyle(ObsGlass.live)
                    }
                }
            }

            Rectangle().fill(ObsGlass.divider).frame(height: 1)

            HStack(spacing: 8) {
                GlassActionButton(
                    title: "Mirror S25",
                    icon: "iphone",
                    primary: true,
                    disabled: vm.isShuttingDown || vm.status?.paused == true || vm.continuity.mirror?.mirrorReady == false
                ) {
                    vm.launchMirror(mode: "display")
                }
                GlassActionButton(
                    title: vm.isRingingPhone ? "Stop Ring" : "Ring S25",
                    icon: "bell.and.waves.left.and.right",
                    primary: false,
                    disabled: phoneUnavailable
                ) {
                    vm.toggleRingPhone()
                }
            }

            HStack(spacing: 8) {
                GlassActionButton(title: "Take Photo", icon: "camera", primary: false, disabled: phoneUnavailable) {
                    vm.captureFromPhone(mode: "photo")
                }
                GlassActionButton(title: "Open ~/Phone", icon: "externaldrive", primary: false, disabled: phoneUnavailable) {
                    vm.openFinderPhone()
                }
            }

            HStack(spacing: 8) {
                GlassActionButton(
                    title: vm.s25CameraRequested ? "Stop Cam" : "S25 Cam",
                    icon: "video.fill",
                    primary: false,
                    disabled: phoneUnavailable
                ) {
                    vm.toggleS25Camera()
                }
                GlassActionButton(
                    title: vm.s25MicRequested ? "Stop Mic" : "S25 Mic",
                    icon: "mic.fill",
                    primary: false,
                    disabled: phoneUnavailable
                ) {
                    vm.toggleS25Mic()
                }
            }

            if !vm.continuity.mediaState.title.isEmpty {
                Rectangle().fill(ObsGlass.divider).frame(height: 1)
                HStack {
                    VStack(alignment: .leading, spacing: 1) {
                        Text(vm.continuity.mediaState.title)
                            .font(.system(size: 12, weight: .medium))
                            .lineLimit(1)
                        Text(vm.continuity.mediaState.artist)
                            .font(.system(size: 11))
                            .foregroundStyle(ObsGlass.textSecondary)
                            .lineLimit(1)
                    }
                    Spacer()
                    GlassIconButton(systemName: "backward.fill", label: "Previous track") { vm.mediaControl("previous") }
                    GlassIconButton(
                        systemName: vm.continuity.mediaState.isPlaying ? "pause.fill" : "play.fill",
                        label: vm.continuity.mediaState.isPlaying ? "Pause playback" : "Play media"
                    ) { vm.mediaControl("play_pause") }
                    GlassIconButton(systemName: "forward.fill", label: "Next track") { vm.mediaControl("next") }
                }
            }

            if let clip = vm.continuity.clipboard {
                Rectangle().fill(ObsGlass.divider).frame(height: 1)
                HStack {
                    let preview = clip.kind == "image"
                        ? "[Image]"
                        : clip.text.replacingOccurrences(of: "\n", with: " ")
                    Text("Clip: \(preview)")
                        .font(.system(size: 11))
                        .foregroundStyle(ObsGlass.textSecondary)
                        .lineLimit(1)
                    Spacer()
                    Button("Copy") { vm.copyClipboardItemToMac(clip) }
                        .buttonStyle(.link)
                        .font(.system(size: 11))
                }
            }

            Rectangle().fill(ObsGlass.divider).frame(height: 1)

            HStack(spacing: 10) {
                Button("Open AirBridge") { onOpenMainWindow() }
                    .buttonStyle(.link)
                Spacer()
                Button(vm.status?.paused == true ? "Start" : "Stop") { vm.togglePause() }
                    .buttonStyle(.link)
                    .foregroundStyle(vm.status?.paused == true ? ObsGlass.live : ObsGlass.paused)
                    .disabled(vm.isShuttingDown)
                Button(vm.isShuttingDown ? "Quitting..." : "Quit") { onQuit() }
                    .buttonStyle(.link)
                    .foregroundStyle(ObsGlass.danger)
                    .disabled(vm.isShuttingDown)
            }
        }
        .padding(14)
        .frame(width: 332)
        .foregroundStyle(ObsGlass.textPrimary)
        .background(ObsGlass.canvasWash)
    }
}
