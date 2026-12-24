import SwiftUI

struct ContentView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        ZStack {
            AmbientGlassBackdrop()

            VStack(spacing: 0) {
                HeaderAndTabs(vm: vm)

                if vm.continuity.callState.state != "idle" {
                    callOverlayBanner(vm.continuity.callState)
                        .padding(.horizontal, 22)
                        .padding(.top, 10)
                }

                Group {
                    switch vm.selectedTab {
                    case .overview:
                        BridgeOverviewView(vm: vm)
                    case .continuity:
                        ContinuityHubView(vm: vm)
                    case .messagesCalls:
                        MessagesCallsView(vm: vm)
                    case .files:
                        DualFilesView(vm: vm)
                            .onAppear { vm.loadDualFiles() }
                            .onChange(of: vm.status?.phone?.ip) { _, _ in vm.loadDualFiles() }
                    case .sync:
                        SyncRulesView(vm: vm)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .frame(minWidth: 900, minHeight: 600)
        .foregroundStyle(ObsGlass.textPrimary)
    }

    @ViewBuilder
    private func callOverlayBanner(_ call: CallStateDTO) -> some View {
        GlassPanel(cornerRadius: 14) {
            HStack(spacing: 12) {
                Image(systemName: call.state == "ringing" ? "phone.connection.fill" : "phone.fill")
                    .font(.system(size: 18))
                    .foregroundStyle(ObsGlass.live)
                VStack(alignment: .leading, spacing: 2) {
                    Text(call.state == "ringing" ? "Incoming Call on Galaxy S25" : "Active Call on Galaxy S25")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(ObsGlass.accent)
                    Text(call.displayName.isEmpty ? call.number : "\(call.displayName) (\(call.number))")
                        .font(.system(size: 14, weight: .semibold))
                }
                Spacer()
                if call.state == "ringing" {
                    GlassActionButton(title: "Answer", icon: "phone.fill", primary: true) {
                        vm.callAction("answer")
                    }
                    GlassActionButton(title: "Decline + SMS", icon: "message.fill", primary: false) {
                        vm.callAction("decline_sms", number: call.number, message: vm.declineSmsInput)
                    }
                }
                GlassActionButton(title: "End Call", icon: "phone.down.fill", primary: false) {
                    vm.callAction("end")
                }
            }
        }
    }
}
