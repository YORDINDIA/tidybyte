import Combine
import UIKit

@MainActor
final class ShortcutAppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        configurationForConnecting connectingSceneSession: UISceneSession,
        options: UIScene.ConnectionOptions
    ) -> UISceneConfiguration {
        let configuration = connectingSceneSession.configuration
        if connectingSceneSession.role == .windowApplication {
            configuration.delegateClass = ShortcutSceneDelegate.self
        }
        return configuration
    }
}

@MainActor
final class ShortcutSceneDelegate: NSObject, UIWindowSceneDelegate, ObservableObject {
    // SwiftUI injects this delegate into the environment of the receiving window.
    let pendingShortcut = PendingRoute()

    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        if let item = connectionOptions.shortcutItem {
            _ = enqueue(item)
        }
    }

    func windowScene(
        _ windowScene: UIWindowScene,
        performActionFor shortcutItem: UIApplicationShortcutItem,
        completionHandler: @escaping (Bool) -> Void
    ) {
        completionHandler(enqueue(shortcutItem))
    }

    /// RootView consumes this once, including when the scene connects before the view appears.
    private func enqueue(_ item: UIApplicationShortcutItem) -> Bool {
        guard let bundleID = Bundle.main.bundleIdentifier else { return false }
        let link: DeepLink
        switch item.type {
        case "\(bundleID).swipe": link = .swipe
        case "\(bundleID).screenshots": link = .cleanupTool(.screenshots)
        case "\(bundleID).duplicates": link = .cleanupTool(.duplicates)
        case "\(bundleID).largeFiles": link = .cleanupTool(.largeFiles)
        default: return false
        }
        pendingShortcut.link = link
        return true
    }
}
