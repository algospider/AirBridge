import SwiftUI

struct BridgeOverviewView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                if vm.showConnectSheet {
                    GlassPanel {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack(spacing: 8) {
                                Text("Connect Phone Over Wi-Fi (Zero USB)")
                                    .font(.system(size: 13, weight: .semibold))
                                    .onAppear {
                                        if vm.discoveredPhones.isEmpty && !vm.discoveringPhones {
                                            vm.discoverPhonesOnWifi()
                                        }
                                    }
                                Spacer()
                                GlassActionButton(
                                    title: vm.discoveringPhones ? "Scanning..." : "Scan Wi-Fi",
                                    icon: "dot.radiowaves.left.and.right",
                                    primary: false,
                                    disabled: vm.discoveringPhones
                                ) {
                                    vm.discoverPhonesOnWifi()
                                }
                                GlassActionButton(title: "Auto Connect", icon: "bolt.horizontal", primary: false) {
                                    vm.connectPhone(host: "", token: vm.connectTokenInput)
                                }
                            }
                            if !vm.discoveredPhones.isEmpty {
                                ScrollView(.horizontal, showsIndicators: false) {
                                    HStack(spacing: 8) {
                                        ForEach(vm.discoveredPhones) { phone in
                                            Button {
                                                vm.connectHostInput = phone.host
                                                vm.startWirelessPair(host: phone.host)
                                            } label: {
                                                HStack(spacing: 6) {
                                                    Image(systemName: "iphone.radiowaves.left.and.right")
                                                        .font(.system(size: 11))
                                                        .foregroundStyle(ObsGlass.live)
                                                    Text("\(phone.model) (\(phone.host))")
                                                        .font(.system(size: 11, weight: .medium))
                                                        .foregroundStyle(ObsGlass.textPrimary)
                                                }
                                                .padding(.horizontal, 10)
                                                .padding(.vertical, 5)
                                                .background(ObsGlass.surfaceElevated, in: Capsule())
                                                .overlay(Capsule().strokeBorder(ObsGlass.hairline, lineWidth: 1))
                                            }
                                            .buttonStyle(.plain)
                                        }
                                    }
                                }
                            }
                            HStack(spacing: 8) {
                                TextField("Phone IP (e.g. 192.168.1.50)", text: $vm.connectHostInput)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: 13, design: .monospaced))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 7)
                                    .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(ObsGlass.hairline, lineWidth: 1))
                                SecureField("Token (auto-filled by Wireless Pair)", text: $vm.connectTokenInput)
                                    .textFieldStyle(.plain)
                                    .font(.system(size: 13, design: .monospaced))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 7)
                                    .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(ObsGlass.hairline, lineWidth: 1))
                                GlassActionButton(title: "Pair Wirelessly", icon: "checkmark.shield.fill", primary: true) {
                                    vm.startWirelessPair(host: vm.connectHostInput)
                                }
                                GlassActionButton(title: "Connect", icon: "checkmark", primary: false) {
                                    vm.connectPhone(host: vm.connectHostInput, token: vm.connectTokenInput)
                                }
                            }
                            if let code = vm.wirelessPairCode {
                                HStack(spacing: 10) {
                                    Image(systemName: "key.radiowaves.forward.fill")
                                        .foregroundStyle(ObsGlass.accent)
                                    Text("Tap Approve on Galaxy S25 · Code:")
                                        .font(.system(size: 12, weight: .medium))
                                    Text(code)
                                        .font(.system(size: 15, weight: .bold, design: .monospaced).monospacedDigit())
                                        .foregroundStyle(ObsGlass.live)
                                    Spacer()
                                    GlassActionButton(title: "Cancel", icon: "xmark", primary: false) {
                                        vm.cancelWirelessPair()
                                    }
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 8)
                                .background(ObsGlass.surfaceElevated, in: RoundedRectangle(cornerRadius: 9))
                                .overlay(RoundedRectangle(cornerRadius: 9).strokeBorder(ObsGlass.accent.opacity(0.45), lineWidth: 1))
                            }
                            if let fb = vm.connectFeedback {
                                Text(fb)
                                    .font(.system(size: 11))
                                    .foregroundStyle(ObsGlass.accent)
                            }
                        }
                    }
                }

                HStack(spacing: 14) {
                    GlassPanel {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Label(vm.status?.config.device_name ?? "Phone Storage", systemImage: "iphone")
                                    .font(.system(size: 14, weight: .semibold))
                                Spacer()
                                if let p = vm.status?.phone {
                                    Text("\(p.batteryLevel)% \(p.batteryCharging ? "charging" : "")")
                                        .font(.system(size: 11).monospacedDigit())
                                        .foregroundStyle(ObsGlass.textSecondary)
                                }
                            }
                            if let p = vm.status?.phone {
                                Text("\(formatByteCount(p.usedBytes)) used of \(formatByteCount(p.totalBytes))")
                                    .font(.system(size: 16, weight: .medium).monospacedDigit())
                                ProgressView(value: Double(p.usedBytes), total: Double(max(1, p.totalBytes)))
                                    .tint(ObsGlass.accent)
                                HStack {
                                    Text("\(formatByteCount(p.freeBytes)) free")
                                        .font(.system(size: 12).monospacedDigit())
                                        .foregroundStyle(ObsGlass.textSecondary)
                                    Spacer()
                                    Button("Open ~/Phone") { vm.openFinderPhone() }
                                        .buttonStyle(.link)
                                        .foregroundStyle(ObsGlass.accent)
                                }
                            } else {
                                Text(
                                    vm.status?.paused == true
                                    ? "Service stopped — click Start in header to resume."
                                    : "Open AirBridge on your phone over Wi-Fi, or click Connect above."
                                )
                                    .font(.system(size: 13))
                                    .foregroundStyle(ObsGlass.textSecondary)
                            }
                        }
                    }

                    GlassPanel {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                Label("Mac Shared Storage", systemImage: "laptopcomputer")
                                    .font(.system(size: 14, weight: .semibold))
                                Spacer()
                                if let m = vm.status?.mac {
                                    Text(m.platform)
                                        .font(.system(size: 11))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                }
                            }
                            if let m = vm.status?.mac {
                                Text("\(formatByteCount(m.usedBytes)) used of \(formatByteCount(m.totalBytes))")
                                    .font(.system(size: 16, weight: .medium).monospacedDigit())
                                ProgressView(value: Double(m.usedBytes), total: Double(max(1, m.totalBytes)))
                                    .tint(ObsGlass.live)
                                HStack {
                                    Text("System Files & Mac Files read \(m.shareRoot) live")
                                        .font(.system(size: 12))
                                        .foregroundStyle(ObsGlass.textSecondary)
                                        .lineLimit(1)
                                    Spacer()
                                    Button("Browse Dual Files") { vm.selectedTab = .files }
                                        .buttonStyle(.link)
                                        .foregroundStyle(ObsGlass.accent)
                                }
                            }
                        }
                    }
                }

                if let clutter = vm.status?.phone?.clutterCount, clutter > 0 {
                    GlassPanel {
                        HStack {
                            Label("\(clutter) stray XML dumps found in /sdcard/", systemImage: "sparkles")
                                .font(.system(size: 13, weight: .medium))
                            Spacer()
                            GlassActionButton(title: "Archive to Trash", icon: nil, primary: false) {
                                vm.cleanupClutter()
                            }
                        }
                    }
                }

                // Continuity Quick Suite
                GlassPanel {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Label("Continuity Suite", systemImage: "sparkles.rectangle.stack")
                                .font(.system(size: 14, weight: .semibold))
                            Spacer()
                            if let tel = vm.continuity.phoneTelemetry, tel.dndEnabled == true {
                                Text("DND Active")
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundStyle(ObsGlass.paused)
                            }
                        }
                        HStack(spacing: 8) {
                            GlassActionButton(
                                title: "Mirror S25",
                                icon: "iphone.gen3.radiowaves.left.and.right",
                                primary: true,
                                disabled: vm.status?.paused == true || vm.status?.phone == nil
                            ) {
                                vm.openWirelessMirror()
                            }
                            GlassActionButton(
                                title: vm.isRingingPhone ? "Stop Ring" : "Ring S25",
                                icon: "bell.and.waves.left.and.right",
                                primary: false,
                                disabled: vm.status?.phone == nil
                            ) {
                                vm.toggleRingPhone()
                            }
                            GlassActionButton(
                                title: "Take Photo",
                                icon: "camera",
                                primary: false,
                                disabled: vm.status?.phone == nil
                            ) {
                                vm.captureFromPhone(mode: "photo")
                            }
                            GlassActionButton(
                                title: "Push Clipboard",
                                icon: "doc.on.clipboard",
                                primary: false,
                                disabled: vm.status?.phone == nil
                            ) {
                                vm.sendCurrentMacClipboardNow()
                            }
                            GlassActionButton(
                                title: "Handoff Tab",
                                icon: "safari",
                                primary: false,
                                disabled: vm.status?.phone == nil
                            ) {
                                vm.handoffActiveBrowserTab()
                            }
                        }
                        if let clip = vm.continuity.clipboard {
                            Text("Latest Clipboard (\(clip.origin.uppercased())): \(clip.kind == "image" ? "[Image]" : clip.text)")
                                .font(.system(size: 12))
                                .foregroundStyle(ObsGlass.textSecondary)
                                .lineLimit(1)
                        }
                    }
                }

                GlassPanel {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("Recent Activity")
                                .font(.system(size: 14, weight: .semibold))
                            Spacer()
                            Text(vm.status?.lastSyncSummary ?? "Ready")
                                .font(.system(size: 11).monospacedDigit())
                                .foregroundStyle(ObsGlass.textSecondary)
                        }
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)
                        let items = vm.status?.history ?? []
                        if items.isEmpty {
                            Text("No manual transfers yet. Browse ~/Phone in Finder or Mac Drive on your phone.")
                                .font(.system(size: 12))
                                .foregroundStyle(ObsGlass.textSecondary)
                                .padding(.vertical, 8)
                        } else {
                            VStack(spacing: 0) {
                                ForEach(items.prefix(10)) { item in
                                    HStack(spacing: 10) {
                                        Text(item.op.uppercased())
                                            .font(.system(size: 10, weight: .semibold))
                                            .foregroundStyle(ObsGlass.accent)
                                            .frame(width: 58, alignment: .leading)
                                        Text(item.rel_path)
                                            .font(.system(size: 12))
                                            .foregroundStyle(ObsGlass.textPrimary)
                                            .lineLimit(1)
                                        Spacer()
                                        Text(item.bytesHuman)
                                            .font(.system(size: 11).monospacedDigit())
                                            .foregroundStyle(ObsGlass.textSecondary)
                                    }
                                    .padding(.vertical, 7)
                                    Rectangle().fill(ObsGlass.divider).frame(height: 1)
                                }
                            }
                        }
                    }
                }
            }
            .padding(22)
        }
    }
}
