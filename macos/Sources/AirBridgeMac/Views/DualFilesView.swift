import SwiftUI

struct DualFilesView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Text("Dual File Access")
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(ObsGlass.textSecondary)
                Spacer()
                GlassActionButton(title: "Sort: \(vm.sortLabel)", icon: "arrow.up.arrow.down", primary: false) {
                    vm.cycleSort()
                }
            }
            .padding(.horizontal, 22)
            .padding(.top, 12)

            HStack(spacing: 14) {
                GlassPanel {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Label("Phone  /\(vm.phonePath)", systemImage: "iphone")
                                .font(.system(size: 13, weight: .semibold))
                                .lineLimit(1)
                            Spacer()
                            if !vm.phonePath.isEmpty {
                                GlassIconButton(systemName: "chevron.up") {
                                    let parent = (vm.phonePath as NSString).deletingLastPathComponent
                                    vm.loadPhoneDir(parent == "." ? "" : parent)
                                }
                            }
                            GlassIconButton(systemName: "arrow.clockwise") {
                                vm.loadPhoneDir(vm.phonePath)
                            }
                        }
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)
                        ScrollView {
                            if let err = vm.phoneError {
                                Text(err)
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textSecondary)
                                    .padding(.vertical, 16)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            } else if vm.phoneEntries.isEmpty {
                                Text("Empty folder")
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textMuted)
                                    .padding(.vertical, 16)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            } else {
                                LazyVStack(spacing: 0) {
                                    ForEach(vm.phoneEntries) { entry in
                                        DualFileRow(
                                            entry: entry,
                                            folderTint: ObsGlass.accent,
                                            actionTitle: "-> Mac",
                                            onOpenDir: { vm.loadPhoneDir(entry.path) },
                                            onTransfer: { vm.pullFromPhone(entry) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                GlassPanel {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            Label("Mac  ~/\(vm.macPath)", systemImage: "laptopcomputer")
                                .font(.system(size: 13, weight: .semibold))
                                .lineLimit(1)
                            Spacer()
                            if !vm.macPath.isEmpty {
                                GlassIconButton(systemName: "chevron.up") {
                                    let parent = (vm.macPath as NSString).deletingLastPathComponent
                                    vm.loadMacDir(parent == "." ? "" : parent)
                                }
                            }
                            GlassIconButton(systemName: "arrow.clockwise") {
                                vm.loadMacDir(vm.macPath)
                            }
                        }
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)
                        ScrollView {
                            if let err = vm.macError {
                                Text(err)
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textSecondary)
                                    .padding(.vertical, 16)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            } else if vm.macEntries.isEmpty {
                                Text("Empty folder")
                                    .font(.system(size: 12))
                                    .foregroundStyle(ObsGlass.textMuted)
                                    .padding(.vertical, 16)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                            } else {
                                LazyVStack(spacing: 0) {
                                    ForEach(vm.macEntries) { entry in
                                        DualFileRow(
                                            entry: entry,
                                            folderTint: ObsGlass.live,
                                            actionTitle: "-> Phone",
                                            onOpenDir: { vm.loadMacDir(entry.path) },
                                            onTransfer: { vm.pushToPhone(entry) }
                                        )
                                    }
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

private struct DualFileRow: View {
    let entry: FileEntryDTO
    let folderTint: Color
    let actionTitle: String
    let onOpenDir: () -> Void
    let onTransfer: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Image(systemName: entry.isDir ? "folder.fill" : "doc")
                    .foregroundStyle(entry.isDir ? folderTint : ObsGlass.textSecondary)
                    .frame(width: 16)
                Text(entry.name)
                    .font(.system(size: 13))
                    .foregroundStyle(entry.name.hasPrefix(".") ? ObsGlass.textSecondary : ObsGlass.textPrimary)
                    .lineLimit(1)
                Spacer()
                if !entry.isDir {
                    Text(formatByteCount(entry.size))
                        .font(.system(size: 11).monospacedDigit())
                        .foregroundStyle(ObsGlass.textMuted)
                    Button(actionTitle, action: onTransfer)
                        .buttonStyle(.plain)
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(ObsGlass.accent)
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(ObsGlass.accent.opacity(0.18), in: Capsule())
                }
            }
            .padding(.horizontal, 6)
            .padding(.vertical, 7)
            .contentShape(Rectangle())
            .onTapGesture { if entry.isDir { onOpenDir() } }

            Rectangle().fill(ObsGlass.divider).frame(height: 1)
        }
    }
}
