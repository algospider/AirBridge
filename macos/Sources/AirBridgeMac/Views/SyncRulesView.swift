import SwiftUI

struct SyncRulesView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                GlassPanel {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("Skip .nomedia folders during backup")
                                .font(.system(size: 14, weight: .medium))
                            Text("Folders containing .nomedia or .thumbnails are excluded on both Phone and Mac")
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

                GlassPanel {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Synced Folders (~/PhoneSync <-> /sdcard)")
                            .font(.system(size: 14, weight: .semibold))
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)
                        if let folders = vm.status?.config.folders {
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
                                            Text("2-Way Sync").tag("two_way")
                                            Text("Phone -> Mac").tag("phone_to_mac")
                                            Text("Mac -> Phone").tag("mac_to_phone")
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
