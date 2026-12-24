import SwiftUI

struct HeaderAndTabs: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    HStack(spacing: 8) {
                        Text("AirBridge")
                            .font(.system(size: 20, weight: .semibold))
                            .foregroundStyle(ObsGlass.textPrimary)
                        Circle()
                            .fill(statusDotColor)
                            .frame(width: 7, height: 7)
                        Text(statusText)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(statusDotColor)
                    }
                    Text(headerSubtitle)
                        .font(.system(size: 12).monospacedDigit())
                        .foregroundStyle(ObsGlass.textSecondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
                .layoutPriority(1)

                Spacer(minLength: 8)

                if let msg = vm.busyMessage {
                    Text(msg)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(ObsGlass.accent)
                        .lineLimit(1)
                        .truncationMode(.middle)
                        .frame(maxWidth: 220)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(ObsGlass.surfaceElevated, in: Capsule())
                }

                GlassActionButton(title: "Connect", icon: "link", primary: false) {
                    vm.showConnectSheet.toggle()
                }
                .fixedSize(horizontal: true, vertical: false)
                GlassActionButton(
                    title: vm.status?.mounted == true ? "Open Finder" : "Mount ~/Phone",
                    icon: "externaldrive",
                    primary: true,
                    disabled: vm.status?.paused == true || vm.status?.phone == nil
                ) {
                    if vm.status?.mounted == true {
                        vm.openFinderPhone()
                    } else {
                        vm.toggleMount()
                    }
                }
                .fixedSize(horizontal: true, vertical: false)
                if vm.status?.mounted == true {
                    GlassActionButton(title: "Eject", icon: "eject", primary: false) {
                        vm.toggleMount()
                    }
                    .fixedSize(horizontal: true, vertical: false)
                }
                GlassActionButton(
                    title: vm.status?.paused == true ? "Start" : "Stop",
                    icon: vm.status?.paused == true ? "play.fill" : "pause.fill",
                    primary: false
                ) {
                    vm.togglePause()
                }
                .fixedSize(horizontal: true, vertical: false)

                Button {
                    vm.shutdownAndQuit()
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "xmark")
                            .font(.system(size: 10, weight: .semibold))
                        Text(vm.isShuttingDown ? "Stopping..." : "Quit")
                            .font(.system(size: 12, weight: .medium))
                    }
                    .foregroundStyle(vm.isShuttingDown ? ObsGlass.textMuted : ObsGlass.danger)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(ObsGlass.dangerBg, in: Capsule())
                    .overlay(Capsule().strokeBorder(ObsGlass.danger.opacity(0.32), lineWidth: 1))
                }
                .buttonStyle(.plain)
                .disabled(vm.isShuttingDown)
                .help("Stop sync, unmount Finder, and quit cleanly (0% battery)")
            }
            .padding(.horizontal, 22)
            .padding(.top, 32)
            .padding(.bottom, 12)

            HStack(spacing: 24) {
                ForEach(AirTab.allCases, id: \.self) { tab in
                    let active = vm.selectedTab == tab
                    Button {
                        withAnimation(.easeOut(duration: 0.16)) {
                            vm.selectedTab = tab
                        }
                    } label: {
                        VStack(spacing: 8) {
                            HStack(spacing: 5) {
                                Text(tab.rawValue)
                                    .font(.system(size: 13, weight: active ? .semibold : .regular))
                                    .foregroundStyle(active ? ObsGlass.accent : ObsGlass.textSecondary)
                                if tab == .continuity && !vm.continuity.notifications.isEmpty {
                                    Text("\(vm.continuity.notifications.count)")
                                        .font(.system(size: 10, weight: .bold).monospacedDigit())
                                        .foregroundStyle(ObsGlass.accentText)
                                        .padding(.horizontal, 5)
                                        .padding(.vertical, 1)
                                        .background(ObsGlass.accent, in: Capsule())
                                }
                            }
                            Rectangle()
                                .fill(active ? ObsGlass.accent : Color.clear)
                                .frame(height: 2)
                        }
                        .fixedSize(horizontal: true, vertical: false)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                }
                Spacer()
            }
            .padding(.horizontal, 22)

            Rectangle()
                .fill(ObsGlass.hairline)
                .frame(height: 1)
        }
    }

    private var statusDotColor: Color {
        if vm.status?.paused == true { return ObsGlass.paused }
        if vm.status?.phone != nil { return ObsGlass.live }
        return ObsGlass.textMuted
    }

    private var statusText: String {
        if vm.status?.paused == true { return "Stopped" }
        if vm.status?.phone != nil { return "Live" }
        return "Searching"
    }

    private var headerSubtitle: String {
        if let p = vm.status?.phone {
            return "\(p.model) (\(p.ip):\(p.port))  ↔  \(vm.status?.mac?.name ?? "Mac") (\(vm.status?.mac?.ip ?? "LAN"):\(vm.status?.mac?.port ?? 8788))"
        }
        return "Live dual Wi-Fi storage · Access Phone in ~/Phone & Mac in System Files"
    }
}
