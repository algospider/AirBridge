import SwiftUI

struct ContentView: View {
    @ObservedObject var vm: BridgeViewModel

    var body: some View {
        ZStack {
            AmbientGlassBackdrop()

            VStack(spacing: 0) {
                HeaderAndTabs(vm: vm)

                Group {
                    switch vm.selectedTab {
                    case .overview:
                        BridgeOverviewView(vm: vm)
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
        .frame(minWidth: 820, minHeight: 560)
        .foregroundStyle(ObsGlass.textPrimary)
    }
}
