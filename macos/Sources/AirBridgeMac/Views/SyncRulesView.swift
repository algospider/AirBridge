import SwiftUI

struct SyncRulesView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                GlassPanel {
                    VStack(alignment: .leading, spacing: 14) {
                        Text("Live Wireless Drives")
                            .font(.system(size: 14, weight: .semibold))

                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Auto-mount Phone in Finder (~/Phone)")
                                    .font(.system(size: 13, weight: .medium))
                                Text("Stream phone files live over WebDAV without duplicating folders onto your Mac")
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textSecondary)
                            }
                            Spacer()
                            Toggle("", isOn: Binding(
                                get: { vm.status?.config.auto_mount_finder ?? true },
                                set: { vm.setAutoMountFinder($0) }
                            ))
                            .labelsHidden()
                            .tint(ObsGlass.accent)
                        }

                        Rectangle().fill(ObsGlass.divider).frame(height: 1)

                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Hide .nomedia & .thumbnails folders")
                                    .font(.system(size: 13, weight: .medium))
                                Text("Keeps hidden media-cache directories excluded across wireless tools")
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textSecondary)
                            }
                            Spacer()
                            Toggle("", isOn: Binding(
                                get: { vm.status?.config.skip_nomedia ?? true },
                                set: { vm.setSkipNomedia($0) }
                            ))
                            .labelsHidden()
                            .tint(ObsGlass.accent)
                        }
                    }
                }

                GlassPanel {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Apple-Style Continuity")
                            .font(.system(size: 14, weight: .semibold))

                        let c = vm.status?.config.continuity
                        ContinuitySettingToggle(
                            title: "Universal Clipboard (Mac ↔ S25)",
                            subtitle: "Automatically sync text & image clips without duplicate loops",
                            isOn: Binding(
                                get: { c?.clipboard_sync ?? true },
                                set: { vm.updateContinuitySetting("clipboard_sync", value: $0) }
                            )
                        )
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)
                        ContinuitySettingToggle(
                            title: "Live Notification Mirroring & Inline Reply",
                            subtitle: "Mirror S25 alerts to macOS Notification Center with direct reply",
                            isOn: Binding(
                                get: { c?.notification_sync ?? true },
                                set: { vm.updateContinuitySetting("notification_sync", value: $0) }
                            )
                        )
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)
                        ContinuitySettingToggle(
                            title: "Auto-open Handoff URLs on Mac",
                            subtitle: "Immediately open links shared from Galaxy S25 in your default browser",
                            isOn: Binding(
                                get: { c?.handoff_auto_open ?? false },
                                set: { vm.updateContinuitySetting("handoff_auto_open", value: $0) }
                            )
                        )

                        if !vm.continuity.mutedPackages.isEmpty {
                            Rectangle().fill(ObsGlass.divider).frame(height: 1)
                            Text("Muted Notification Apps")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(ObsGlass.textSecondary)
                            ForEach(vm.continuity.mutedPackages, id: \.self) { pkg in
                                HStack {
                                    Text(pkg)
                                        .font(.system(size: 12, design: .monospaced))
                                    Spacer()
                                    Button("Unmute") { vm.toggleMutePackage(pkg, muted: false) }
                                        .buttonStyle(.link)
                                        .foregroundStyle(ObsGlass.accent)
                                }
                            }
                        }
                    }
                }

                GlassPanel {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            VStack(alignment: .leading, spacing: 3) {
                                Text("Optional Background Folder Copy (~/PhoneSync)")
                                    .font(.system(size: 14, weight: .semibold))
                                Text("Off by default for pure real-time storage access with zero duplicate copies")
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textSecondary)
                            }
                            Spacer()
                            Toggle("", isOn: Binding(
                                get: { vm.status?.config.auto_sync_enabled ?? false },
                                set: { vm.setAutoSyncEnabled($0) }
                            ))
                            .labelsHidden()
                            .tint(ObsGlass.accent)
                        }

                        if vm.status?.config.auto_sync_enabled == true, let folders = vm.status?.config.folders {
                            Rectangle().fill(ObsGlass.divider).frame(height: 1)
                            HStack {
                                Text("Mirrored folders")
                                    .font(.system(size: 12, weight: .medium))
                                    .foregroundStyle(ObsGlass.textSecondary)
                                Spacer()
                                GlassActionButton(title: "Copy Folders Now", icon: "arrow.triangle.2.circlepath", primary: false) {
                                    vm.syncNow()
                                }
                            }
                            VStack(spacing: 0) {
                                ForEach(folders) { folder in
                                    HStack {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text("~/PhoneSync/\(folder.local)")
                                                .font(.system(size: 13, weight: .medium))
                                            Text("/sdcard/\(folder.remote)")
                                                .font(.system(size: 11))
                                                .foregroundStyle(ObsGlass.textSecondary)
                                        }
                                        Spacer()
                                        Picker("", selection: Binding(
                                            get: { folder.mode },
                                            set: { vm.updateFolder(id: folder.id, mode: $0, enabled: folder.enabled) }
                                        )) {
                                            Text("2-Way Copy").tag("two_way")
                                            Text("Phone → Mac").tag("phone_to_mac")
                                            Text("Mac → Phone").tag("mac_to_phone")
                                        }
                                        .frame(width: 145)

                                        Toggle("", isOn: Binding(
                                            get: { folder.enabled },
                                            set: { vm.updateFolder(id: folder.id, mode: folder.mode, enabled: $0) }
                                        ))
                                        .labelsHidden()
                                        .tint(ObsGlass.accent)
                                    }
                                    .padding(.vertical, 8)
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

private struct ContinuitySettingToggle: View {
    let title: String
    let subtitle: String
    @Binding var isOn: Bool

    var body: some View {
        HStack {
            VStack(alignment: .leading, spacing: 3) {
                Text(title)
                    .font(.system(size: 13, weight: .medium))
                Text(subtitle)
                    .font(.system(size: 12))
                    .foregroundStyle(ObsGlass.textSecondary)
            }
            Spacer()
            Toggle("", isOn: $isOn)
                .labelsHidden()
                .tint(ObsGlass.accent)
        }
    }
}
