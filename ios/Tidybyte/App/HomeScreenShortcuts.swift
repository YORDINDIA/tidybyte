import SwiftUI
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
final class ShortcutSceneDelegate: NSObject, UIWindowSceneDelegate {
    func scene(
        _ scene: UIScene,
        willConnectTo session: UISceneSession,
        options connectionOptions: UIScene.ConnectionOptions
    ) {
        if let item = connectionOptions.shortcutItem {
            _ = enqueue(item, window: session.persistentIdentifier)
        }
    }

    func windowScene(
        _ windowScene: UIWindowScene,
        performActionFor shortcutItem: UIApplicationShortcutItem,
        completionHandler: @escaping (Bool) -> Void
    ) {
        completionHandler(enqueue(shortcutItem, window: windowScene.session.persistentIdentifier))
    }

    /// Goes through `PendingRoute`, not an environment object: a scene restored
    /// without this delegate has none to inject, and RootView would trap reading it.
    private func enqueue(_ item: UIApplicationShortcutItem, window: String) -> Bool {
        guard let bundleID = Bundle.main.bundleIdentifier else { return false }
        let link: DeepLink
        switch item.type {
        case "\(bundleID).swipe": link = .swipe
        case "\(bundleID).screenshots": link = .cleanupTool(.screenshots)
        case "\(bundleID).duplicates": link = .cleanupTool(.duplicates)
        case "\(bundleID).largeFiles": link = .cleanupTool(.largeFiles)
        default: return false
        }
        PendingRoute.shared.enqueue(link, window: window)
        return true
    }
}

/// Hands each icon shortcut to the window that received it, once, also when the
/// scene connects before the view appears.
struct WindowShortcutRouting: ViewModifier {
    let handle: (DeepLink) -> Void
    @State private var window: String?

    func body(content: Content) -> some View {
        content
            .background(WindowReader { window = $0 })
            .onChange(of: window.flatMap { PendingRoute.shared.windowLinks[$0] }, initial: true) { _, _ in
                if let window, let link = PendingRoute.shared.consume(window: window) { handle(link) }
            }
    }
}

/// Reports the scene session identifier of the window that hosts it.
private struct WindowReader: UIViewRepresentable {
    let onChange: @MainActor (String) -> Void

    final class Probe: UIView {
        var onChange: (@MainActor (String) -> Void)?

        override func didMoveToWindow() {
            super.didMoveToWindow()
            guard let id = window?.windowScene?.session.persistentIdentifier else { return }
            // SwiftUI can attach the view during an update, when state must not change.
            Task { @MainActor [onChange] in onChange?(id) }
        }
    }

    func makeUIView(context: Context) -> Probe {
        let probe = Probe()
        probe.isUserInteractionEnabled = false
        probe.onChange = onChange
        return probe
    }

    func updateUIView(_ probe: Probe, context: Context) {}
}
