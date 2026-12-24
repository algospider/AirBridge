import SwiftUI

struct MessagesCallsView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Picker("", selection: $vm.messagesSubTab) {
                    Text("Messages (SMS)").tag(0)
                    Text("Calls & Contacts").tag(1)
                }
                .pickerStyle(.segmented)
                .frame(width: 280)

                Spacer()

                if vm.messagesSubTab == 0 {
                    GlassActionButton(title: "New SMS", icon: "square.and.pencil", primary: true) {
                        vm.showNewSmsSheet.toggle()
                    }
                    GlassIconButton(systemName: "arrow.clockwise", label: "Reload SMS conversations") { vm.loadSmsThreads() }
                } else {
                    GlassIconButton(systemName: "arrow.clockwise", label: "Reload calls and contacts") { vm.loadCallsAndContacts(contactQuery: vm.contactSearch) }
                }
            }
            .padding(.horizontal, 22)
            .padding(.vertical, 12)

            if vm.messagesSubTab == 0 {
                messagesWorkspace
            } else {
                callsWorkspace
            }
        }
        .onAppear {
            vm.loadSmsThreads()
            vm.loadCallsAndContacts()
        }
    }

    private var messagesWorkspace: some View {
        HStack(spacing: 14) {
            GlassPanel {
                VStack(alignment: .leading, spacing: 8) {
                    Text("Conversations")
                        .font(.system(size: 13, weight: .semibold))
                    Rectangle().fill(ObsGlass.divider).frame(height: 1)

                    if let err = vm.smsError, vm.smsThreads.isEmpty {
                        Text(err)
                            .font(.system(size: 12))
                            .foregroundStyle(ObsGlass.paused)
                            .padding(.vertical, 8)
                    } else if vm.smsThreads.isEmpty {
                        Text(
                            vm.status?.phone == nil
                            ? "Connect Galaxy S25 to load Messages."
                            : "Loading threads from Galaxy S25..."
                        )
                            .font(.system(size: 12))
                            .foregroundStyle(ObsGlass.textSecondary)
                            .padding(.vertical, 8)
                    } else {
                        ScrollView {
                            LazyVStack(spacing: 0) {
                                ForEach(vm.smsThreads) { thread in
                                    let active = vm.selectedThread?.threadId == thread.threadId
                                    Button {
                                        vm.showNewSmsSheet = false
                                        vm.loadSmsMessages(thread: thread)
                                    } label: {
                                        VStack(alignment: .leading, spacing: 3) {
                                            HStack {
                                                Text(thread.displayName)
                                                    .font(.system(size: 13, weight: .semibold))
                                                    .foregroundStyle(active ? ObsGlass.accent : ObsGlass.textPrimary)
                                                    .lineLimit(1)
                                                Spacer()
                                                if thread.unreadCount > 0 {
                                                    Text("\(thread.unreadCount)")
                                                        .font(.system(size: 10, weight: .bold).monospacedDigit())
                                                        .foregroundStyle(ObsGlass.accentText)
                                                        .padding(.horizontal, 6)
                                                        .padding(.vertical, 1)
                                                        .background(ObsGlass.accent, in: Capsule())
                                                }
                                            }
                                            Text(thread.snippet)
                                                .font(.system(size: 11))
                                                .foregroundStyle(ObsGlass.textSecondary)
                                                .lineLimit(1)
                                        }
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 8)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        .background(active ? ObsGlass.accent.opacity(0.14) : Color.clear, in: RoundedRectangle(cornerRadius: 8))
                                        .contentShape(Rectangle())
                                    }
                                    .buttonStyle(.plain)
                                    Rectangle().fill(ObsGlass.divider).frame(height: 1)
                                }
                            }
                        }
                    }
                }
            }
            .frame(width: 280)

            GlassPanel {
                VStack(alignment: .leading, spacing: 10) {
                    if vm.showNewSmsSheet {
                        Text("New Message via Galaxy S25")
                            .font(.system(size: 14, weight: .semibold))
                        TextField("Phone number (e.g. +15551234567)", text: $vm.newNumberInput)
                            .textFieldStyle(.plain)
                            .font(.system(size: 13, design: .monospaced))
                            .padding(.horizontal, 10)
                            .padding(.vertical, 8)
                            .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                        Spacer()
                        HStack(spacing: 8) {
                            TextField("Type message...", text: $vm.composerText)
                                .textFieldStyle(.plain)
                                .font(.system(size: 13))
                                .padding(.horizontal, 10)
                                .padding(.vertical, 8)
                                .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                            GlassActionButton(
                                title: "Send SMS",
                                icon: "paperplane.fill",
                                primary: true,
                                disabled: vm.newNumberInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ||
                                    vm.composerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ) {
                                let num = vm.newNumberInput.trimmingCharacters(in: .whitespacesAndNewlines)
                                let txt = vm.composerText.trimmingCharacters(in: .whitespacesAndNewlines)
                                guard !num.isEmpty, !txt.isEmpty else { return }
                                vm.sendSms(address: num, body: txt) {
                                    vm.composerText = ""
                                    vm.showNewSmsSheet = false
                                }
                            }
                        }
                    } else if let thread = vm.selectedThread {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(thread.displayName)
                                    .font(.system(size: 14, weight: .semibold))
                                Text(thread.address)
                                    .font(.system(size: 11, design: .monospaced))
                                    .foregroundStyle(ObsGlass.textSecondary)
                            }
                            Spacer()
                            GlassActionButton(title: "Call", icon: "phone.fill", primary: false) {
                                vm.callAction("dial", number: thread.address)
                            }
                        }
                        Rectangle().fill(ObsGlass.divider).frame(height: 1)

                        ScrollView {
                            LazyVStack(spacing: 8) {
                                ForEach(vm.smsMessages) { msg in
                                    let isMe = msg.type == 2
                                    HStack {
                                        if isMe { Spacer(minLength: 60) }
                                        Text(msg.body)
                                            .font(.system(size: 13))
                                            .foregroundStyle(isMe ? ObsGlass.accentText : ObsGlass.textPrimary)
                                            .padding(.horizontal, 12)
                                            .padding(.vertical, 8)
                                            .background(isMe ? ObsGlass.accent : ObsGlass.surfaceElevated, in: RoundedRectangle(cornerRadius: 12))
                                        if !isMe { Spacer(minLength: 60) }
                                    }
                                }
                            }
                            .padding(.vertical, 4)
                        }

                        HStack(spacing: 8) {
                            TextField("SMS from Mac via Galaxy S25...", text: $vm.composerText)
                                .textFieldStyle(.plain)
                                .font(.system(size: 13))
                                .padding(.horizontal, 10)
                                .padding(.vertical, 8)
                                .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                                .onSubmit { sendInThread(thread) }
                            GlassActionButton(
                                title: "Send",
                                icon: "arrow.up",
                                primary: true,
                                disabled: vm.composerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            ) {
                                sendInThread(thread)
                            }
                        }
                    } else {
                        Text("Select a conversation to view and reply from Mac.")
                            .font(.system(size: 13))
                            .foregroundStyle(ObsGlass.textSecondary)
                        Spacer()
                    }
                }
            }
        }
        .padding(.horizontal, 22)
        .padding(.bottom, 22)
    }

    private var callsWorkspace: some View {
        HStack(spacing: 14) {
            GlassPanel {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Recent Calls")
                        .font(.system(size: 14, weight: .semibold))
                    Rectangle().fill(ObsGlass.divider).frame(height: 1)

                    if let err = vm.callsError, vm.callLogs.isEmpty {
                        Text(err)
                            .font(.system(size: 12))
                            .foregroundStyle(ObsGlass.paused)
                    } else if vm.callLogs.isEmpty {
                        Text(
                            vm.status?.phone == nil
                            ? "Connect Galaxy S25 to view call history."
                            : "No recent call log entries."
                        )
                            .font(.system(size: 12))
                            .foregroundStyle(ObsGlass.textSecondary)
                            .padding(.vertical, 8)
                    } else {
                        ScrollView {
                            LazyVStack(spacing: 0) {
                                ForEach(vm.callLogs) { call in
                                    HStack {
                                        Image(systemName: callIcon(call.type))
                                            .foregroundStyle(call.type == "MISSED" ? ObsGlass.danger : ObsGlass.accent)
                                            .frame(width: 18)
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(call.name.isEmpty ? call.number : call.name)
                                                .font(.system(size: 13, weight: .medium))
                                            Text("\(call.type) · \(call.number)")
                                                .font(.system(size: 11, design: .monospaced))
                                                .foregroundStyle(ObsGlass.textSecondary)
                                        }
                                        Spacer()
                                        GlassIconButton(systemName: "phone.fill") {
                                            vm.callAction("dial", number: call.number)
                                        }
                                    }
                                    .padding(.vertical, 7)
                                    Rectangle().fill(ObsGlass.divider).frame(height: 1)
                                }
                            }
                        }
                    }
                }
            }

            GlassPanel {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Contacts & Quick Dial")
                        .font(.system(size: 14, weight: .semibold))
                    HStack(spacing: 8) {
                        TextField("Search contacts or enter number to dial...", text: $vm.contactSearch)
                            .textFieldStyle(.plain)
                            .font(.system(size: 12))
                            .padding(.horizontal, 10)
                            .padding(.vertical, 7)
                            .background(Color.black.opacity(0.32), in: RoundedRectangle(cornerRadius: 8))
                            .onChange(of: vm.contactSearch) { _, q in vm.loadCallsAndContacts(contactQuery: q) }
                        GlassActionButton(title: "Dial", icon: "phone.arrow.up.right", primary: true, disabled: vm.contactSearch.trimmingCharacters(in: .whitespaces).isEmpty) {
                            vm.callAction("dial", number: vm.contactSearch)
                        }
                    }
                    Rectangle().fill(ObsGlass.divider).frame(height: 1)

                    ScrollView {
                        LazyVStack(spacing: 0) {
                            ForEach(vm.contacts) { c in
                                HStack {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(c.name)
                                            .font(.system(size: 13, weight: .medium))
                                        Text(c.number)
                                            .font(.system(size: 11, design: .monospaced))
                                            .foregroundStyle(ObsGlass.textSecondary)
                                    }
                                    Spacer()
                                    GlassIconButton(systemName: "message.fill") {
                                        vm.newNumberInput = c.number
                                        vm.showNewSmsSheet = true
                                        vm.messagesSubTab = 0
                                    }
                                    GlassIconButton(systemName: "phone.fill") {
                                        vm.callAction("dial", number: c.number)
                                    }
                                }
                                .padding(.vertical, 7)
                                Rectangle().fill(ObsGlass.divider).frame(height: 1)
                            }
                        }
                    }
                }
            }
        }
        .padding(.horizontal, 22)
        .padding(.bottom, 22)
    }

    private func sendInThread(_ thread: SmsThreadDTO) {
        let txt = vm.composerText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !txt.isEmpty else { return }
        vm.sendSms(address: thread.address, body: txt) { vm.composerText = "" }
    }

    private func callIcon(_ type: String) -> String {
        switch type {
        case "OUTGOING": return "phone.arrow.up.right"
        case "MISSED": return "phone.arrow.down.left.fill"
        default: return "phone.arrow.down.left"
        }
    }
}
