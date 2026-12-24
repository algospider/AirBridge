import AppKit
import SwiftUI

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private var statusItem: NSStatusItem!
    private var popover: NSPopover!
    private var window: NSWindow!
    private var viewModel: BridgeViewModel!
    private var rightClickMenu: NSMenu!

    func applicationDidFinishLaunching(_ notification: Notification) {
        if let icns = Bundle.main.image(forResource: "AppIcon") {
            NSApp.applicationIconImage = icns
        }
        viewModel = BridgeViewModel()

        let win = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 980, height: 660),
            styleMask: [.titled, .closable, .miniaturizable, .resizable, .fullSizeContentView],
            backing: .buffered,
            defer: false
        )
        win.title = "AirBridge"
        win.titleVisibility = .hidden
        win.titlebarAppearsTransparent = true
        win.appearance = NSAppearance(named: .darkAqua)
        win.isOpaque = false
        win.backgroundColor = .clear
        win.isMovableByWindowBackground = true
        win.center()
        win.contentView = NSHostingView(rootView: ContentView(vm: viewModel))
        win.isReleasedWhenClosed = false
        win.makeKeyAndOrderFront(nil)
        self.window = win
        NSApp.activate(ignoringOtherApps: true)

        popover = NSPopover()
        popover.behavior = .transient
        popover.contentSize = NSSize(width: 332, height: 350)
        popover.appearance = NSAppearance(named: .darkAqua)
        popover.contentViewController = NSHostingController(
            rootView: MenuBarPopoverView(
                vm: viewModel,
                onOpenMainWindow: { [weak self] in
                    self?.popover.performClose(nil)
                    self?.showWindow()
                },
                onQuit: { [weak self] in
                    self?.popover.performClose(nil)
                    self?.quitCompletely()
                }
            )
        )

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        if let btn = statusItem.button {
            btn.image = NSImage(systemSymbolName: "iphone.and.arrow.forward", accessibilityDescription: "AirBridge")
            btn.action = #selector(statusItemClicked(_:))
            btn.sendAction(on: [.leftMouseUp, .rightMouseUp])
            btn.target = self
        }

        let menu = NSMenu()
        menu.addItem(withTitle: "Show AirBridge Window", action: #selector(showWindow), keyEquivalent: "o").target = self
        menu.addItem(withTitle: "Mirror Galaxy S25", action: #selector(mirrorPhone), keyEquivalent: "m").target = self
        menu.addItem(withTitle: "Open Phone in Finder (~/Phone)", action: #selector(openPhone), keyEquivalent: "p").target = self
        menu.addItem(NSMenuItem.separator())
        menu.addItem(withTitle: "Stop / Resume Bridge", action: #selector(togglePause), keyEquivalent: "").target = self
        menu.addItem(withTitle: "Quit Completely (0% Battery)", action: #selector(quitCompletely), keyEquivalent: "q").target = self
        self.rightClickMenu = menu

        let mainMenu = NSMenu()
        let appMenuItem = NSMenuItem()
        mainMenu.addItem(appMenuItem)
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "Quit AirBridge Completely", action: #selector(quitCompletely), keyEquivalent: "q").target = self
        appMenuItem.submenu = appMenu
        NSApp.mainMenu = mainMenu
    }

    @objc private func statusItemClicked(_ sender: NSStatusBarButton) {
        if let ev = NSApp.currentEvent, ev.type == .rightMouseUp {
            statusItem.menu = rightClickMenu
            statusItem.button?.performClick(nil)
            statusItem.menu = nil
            return
        }
        if popover.isShown {
            popover.performClose(sender)
        } else {
            popover.show(relativeTo: sender.bounds, of: sender, preferredEdge: .minY)
            popover.contentViewController?.view.window?.makeKey()
        }
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag { showWindow() }
        return true
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        return false
    }

    func applicationShouldTerminate(_ sender: NSApplication) -> NSApplication.TerminateReply {
        if viewModel.teardownCompleted { return .terminateNow }
        viewModel.beginShutdown {
            NSApp.reply(toApplicationShouldTerminate: true)
        }
        return .terminateLater
    }

    @objc private func showWindow() {
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    @objc private func mirrorPhone() { viewModel.launchMirror(mode: "display") }
    @objc private func openPhone() { viewModel.openFinderPhone() }
    @objc private func togglePause() { viewModel.togglePause() }
    @objc private func quitCompletely() { viewModel.shutdownAndQuit() }
}

MainActor.assumeIsolated {
    let app = NSApplication.shared
    app.setActivationPolicy(.regular)
    let delegate = AppDelegate()
    app.delegate = delegate
    app.run()
}
