import AppKit
import CryptoKit
import Foundation
import UserNotifications

@MainActor
final class MacClipboardMonitor {
    private var timer: Timer?
    private var lastChangeCount: Int = NSPasteboard.general.changeCount
    private var lastKnownHash: String = ""
    private var onLocalChange: ((String, String, String, String) -> Void)? // (kind, text, imageB64, mime)

    func start(onChange: @escaping (String, String, String, String) -> Void) {
        onLocalChange = onChange
        lastChangeCount = NSPasteboard.general.changeCount
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.45, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.poll() }
        }
    }

    func stop() {
        timer?.invalidate()
        timer = nil
    }

    private func poll() {
        let pb = NSPasteboard.general
        guard pb.changeCount != lastChangeCount else { return }
        lastChangeCount = pb.changeCount

        if let str = pb.string(forType: .string), !str.isEmpty {
            let h = Self.sha256(prefix: "text:", data: Data(str.utf8))
            if h == lastKnownHash { return }
            lastKnownHash = h
            onLocalChange?("text", str, "", "text/plain")
            return
        }

        if let pngData = extractPngData(from: pb), pngData.count <= 8 * 1024 * 1024 {
            let h = Self.sha256(prefix: "image:", data: pngData)
            if h == lastKnownHash { return }
            lastKnownHash = h
            onLocalChange?("image", "", pngData.base64EncodedString(), "image/png")
        }
    }

    func applyRemote(_ item: ClipboardItemDTO) {
        if item.hash == lastKnownHash { return }
        lastKnownHash = item.hash
        let pb = NSPasteboard.general
        pb.clearContents()
        if item.kind == "image", !item.imageBase64.isEmpty,
           let raw = Data(base64Encoded: item.imageBase64),
           let img = NSImage(data: raw) {
            pb.writeObjects([img])
        } else if !item.text.isEmpty {
            pb.setString(item.text, forType: .string)
        }
        lastChangeCount = pb.changeCount
    }

    func applyLocalImageData(_ raw: Data, hash: String) {
        guard let img = NSImage(data: raw) else { return }
        lastKnownHash = hash
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.writeObjects([img])
        lastChangeCount = pb.changeCount
    }

    private func extractPngData(from pb: NSPasteboard) -> Data? {
        if let png = pb.data(forType: .png) { return png }
        if let tiff = pb.data(forType: .tiff),
           let rep = NSBitmapImageRep(data: tiff) {
            return rep.representation(using: .png, properties: [:])
        }
        return nil
    }

    nonisolated static func sha256(prefix: String, data: Data) -> String {
        var combined = Data(prefix.utf8)
        combined.append(data)
        let digest = SHA256.hash(data: combined)
        return digest.map { String(format: "%02x", $0) }.joined()
    }
}

final class MacNotificationBridge: NSObject, UNUserNotificationCenterDelegate {
    private var onReplyAction: ((String, Int, String?) -> Void)?
    private var onDismissAction: ((String) -> Void)?
    private var onOpenHandoffUrl: ((String) -> Void)?
    private var notificationActionMap: [String: (key: String, actionIndex: Int)] = [:]
    private var handoffUrlMap: [String: String] = [:]
    private var authorized = false

    func setup(
        onReply: @escaping (String, Int, String?) -> Void,
        onDismiss: @escaping (String) -> Void,
        onOpenUrl: @escaping (String) -> Void
    ) {
        onReplyAction = onReply
        onDismissAction = onDismiss
        onOpenHandoffUrl = onOpenUrl

        guard Bundle.main.bundleIdentifier != nil else { return }
        let center = UNUserNotificationCenter.current()
        center.delegate = self

        let replyAction = UNTextInputNotificationAction(
            identifier: "REPLY_ACTION",
            title: "Reply",
            options: [],
            textInputButtonTitle: "Send",
            textInputPlaceholder: "Reply from Mac..."
        )
        let dismissAction = UNNotificationAction(
            identifier: "DISMISS_ACTION",
            title: "Dismiss",
            options: [.destructive]
        )
        let replyCategory = UNNotificationCategory(
            identifier: "AIRBRIDGE_REPLY",
            actions: [replyAction, dismissAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        let basicCategory = UNNotificationCategory(
            identifier: "AIRBRIDGE_BASIC",
            actions: [dismissAction],
            intentIdentifiers: [],
            options: [.customDismissAction]
        )
        center.setNotificationCategories([replyCategory, basicCategory])
        center.requestAuthorization(options: [.alert, .sound, .badge]) { [weak self] granted, _ in
            self?.authorized = granted
        }
    }

    func deliverPhoneNotification(_ n: PhoneNotificationDTO) {
        guard Bundle.main.bundleIdentifier != nil else { return }
        let content = UNMutableNotificationContent()
        content.title = n.appName
        content.subtitle = n.title
        content.body = (n.bigText?.isEmpty == false ? n.bigText! : n.text)
        if content.body.isEmpty { content.body = n.title }
        content.threadIdentifier = n.pkg
        content.sound = .default

        if let replyAct = n.actions.first(where: { $0.hasRemoteInput }) {
            content.categoryIdentifier = "AIRBRIDGE_REPLY"
            notificationActionMap[n.key] = (n.key, replyAct.index)
        } else {
            content.categoryIdentifier = "AIRBRIDGE_BASIC"
            notificationActionMap[n.key] = (n.key, n.actions.first?.index ?? 0)
        }

        if let iconB64 = n.appIconBase64, !iconB64.isEmpty,
           let raw = Data(base64Encoded: iconB64) {
            let tmp = FileManager.default.temporaryDirectory
                .appendingPathComponent("ab_icon_\(n.pkg.replacingOccurrences(of: ".", with: "_")).png")
            if (try? raw.write(to: tmp)) != nil,
               let att = try? UNNotificationAttachment(identifier: "icon", url: tmp, options: nil) {
                content.attachments = [att]
            }
        }

        let req = UNNotificationRequest(identifier: n.key, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req, withCompletionHandler: nil)
    }

    func deliverBanner(id: String, title: String, subtitle: String, body: String, openUrl: String? = nil) {
        guard Bundle.main.bundleIdentifier != nil else { return }
        let content = UNMutableNotificationContent()
        content.title = title
        content.subtitle = subtitle
        content.body = body
        content.sound = .default
        if let openUrl, !openUrl.isEmpty {
            handoffUrlMap[id] = openUrl
        }
        let req = UNNotificationRequest(identifier: id, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(req, withCompletionHandler: nil)
    }

    func removeNotification(key: String) {
        guard Bundle.main.bundleIdentifier != nil else { return }
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [key])
        notificationActionMap.removeValue(forKey: key)
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification,
        withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void
    ) {
        completionHandler([.banner, .list, .sound])
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse,
        withCompletionHandler completionHandler: @escaping () -> Void
    ) {
        let id = response.notification.request.identifier
        if let url = handoffUrlMap.removeValue(forKey: id) {
            DispatchQueue.main.async { self.onOpenHandoffUrl?(url) }
            completionHandler()
            return
        }
        if let textResp = response as? UNTextInputNotificationResponse,
           let meta = notificationActionMap[id] {
            let replyText = textResp.userText
            DispatchQueue.main.async { self.onReplyAction?(meta.key, meta.actionIndex, replyText) }
        } else if response.actionIdentifier == "DISMISS_ACTION" || response.actionIdentifier == UNNotificationDismissActionIdentifier {
            DispatchQueue.main.async { self.onDismissAction?(id) }
        }
        completionHandler()
    }
}

enum MacBrowserTabHelper {
    static func activeBrowserTabUrl() -> (url: String, title: String)? {
        let scripts: [(app: String, source: String)] = [
            ("Safari", #"tell application "Safari" to if (count of windows) > 0 then return (URL of current tab of front window) & "\n" & (name of current tab of front window)"#),
            ("Google Chrome", #"tell application "Google Chrome" to if (count of windows) > 0 then return (URL of active tab of front window) & "\n" & (title of active tab of front window)"#),
            ("Arc", #"tell application "Arc" to if (count of windows) > 0 then return (URL of active tab of front window) & "\n" & (title of active tab of front window)"#),
            ("Brave Browser", #"tell application "Brave Browser" to if (count of windows) > 0 then return (URL of active tab of front window) & "\n" & (title of active tab of front window)"#),
        ]
        let running = Set(NSWorkspace.shared.runningApplications.compactMap { $0.localizedName })
        for entry in scripts where running.contains(entry.app) {
            var err: NSDictionary?
            if let script = NSAppleScript(source: entry.source),
               let out = script.executeAndReturnError(&err).stringValue,
               !out.isEmpty {
                let parts = out.components(separatedBy: "\n")
                let url = parts.first?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                let title = parts.dropFirst().joined(separator: " ").trimmingCharacters(in: .whitespacesAndNewlines)
                if url.hasPrefix("http://") || url.hasPrefix("https://") {
                    return (url, title)
                }
            }
        }
        return nil
    }
}

enum MacSoundHelper {
    static func playPing() {
        if let snd = NSSound(named: NSSound.Name("Glass")) {
            snd.play()
        } else {
            NSSound.beep()
        }
    }
}
