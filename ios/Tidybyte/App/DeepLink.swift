import Foundation
import Observation

/// A navigation target reachable from outside the app's own UI — widget taps
/// (via `onOpenURL`) and App Intents (via `PendingRoute`). Both funnel through
/// `AppNavigation.handle(_:)` so there's a single routing code path.
enum DeepLink: Sendable, Equatable {
    case storage
    case activity
    case swipe
    case cleanupHome
    case cleanupTool(CleanupTool)

    /// Parses `tidybyte://<host>[/<tool>]` URLs used by the widget.
    static func from(url: URL) -> DeepLink? {
        guard url.scheme == WidgetLinks.scheme else { return nil }
        switch url.host {
        case WidgetLinks.storageHost: return .storage
        case "activity": return .activity
        case "swipe": return .swipe
        case WidgetLinks.cleanupHost:
            if let segment = url.pathComponents.first(where: { $0 != "/" }),
               let tool = CleanupTool(rawValue: segment) {
                return .cleanupTool(tool)
            }
            return .cleanupHome
        default:
            return nil
        }
    }
}

/// App Intents and reminder taps share `link`; the first window to see it uses it.
/// An icon shortcut is kept for the window that iOS delivered it to.
/// Observable so the view reacts whether the intent's `perform()` runs before
/// the view appears (drained by `.task`) or after (caught by `.onChange`) — the
/// ordering isn't guaranteed for `openAppWhenRun` intents.
@MainActor
@Observable
final class PendingRoute {
    static let shared = PendingRoute()

    var link: DeepLink?

    func consume() -> DeepLink? {
        defer { link = nil }
        return link
    }

    /// Icon shortcuts by scene session identifier.
    private(set) var windowLinks: [String: DeepLink] = [:]

    func enqueue(_ link: DeepLink, window: String) {
        windowLinks[window] = link
    }

    func consume(window: String) -> DeepLink? {
        windowLinks.removeValue(forKey: window)
    }
}
