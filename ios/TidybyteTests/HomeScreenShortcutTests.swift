import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class HomeScreenShortcutTests: XCTestCase {
    override func tearDown() async throws {
        for window in PendingRoute.shared.windowLinks.keys { _ = PendingRoute.shared.consume(window: window) }
        try await super.tearDown()
    }

    private func windowID() throws -> String {
        try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
            .session.persistentIdentifier
    }

    private func deliver(_ item: UIApplicationShortcutItem, to delegate: ShortcutSceneDelegate) throws -> [Bool] {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        var results: [Bool] = []
        delegate.windowScene(scene, performActionFor: item) { results.append($0) }
        return results
    }

    func testInstalledShortcutsQueueTheirDestinationsOnce() throws {
        let entries = try XCTUnwrap(Bundle.main.infoDictionary?["UIApplicationShortcutItems"] as? [[String: String]])
        let destinations: [DeepLink] = [
            .swipe, .cleanupTool(.screenshots), .cleanupTool(.duplicates), .cleanupTool(.largeFiles)
        ]
        XCTAssertEqual(entries.map { $0["UIApplicationShortcutItemTitle"] }, [
            "Swipe", "Screenshots", "Duplicates", "Large Files"
        ])
        let delegate = ShortcutSceneDelegate()
        let window = try windowID()
        for (entry, destination) in zip(entries, destinations) {
            let type = try XCTUnwrap(entry["UIApplicationShortcutItemType"])
            let title = try XCTUnwrap(entry["UIApplicationShortcutItemTitle"])
            let symbol = try XCTUnwrap(entry["UIApplicationShortcutItemIconSymbolName"])
            XCTAssertNotNil(UIImage(systemName: symbol))
            let item = UIApplicationShortcutItem(type: type, localizedTitle: title)
            XCTAssertEqual(try deliver(item, to: delegate), [true])
            XCTAssertEqual(PendingRoute.shared.consume(window: window), destination)
            XCTAssertNil(PendingRoute.shared.consume(window: window))
        }
    }

    func testShortcutStaysInTheReceivingWindow() throws {
        let bundleID = try XCTUnwrap(Bundle.main.bundleIdentifier)
        let item = UIApplicationShortcutItem(type: "\(bundleID).swipe", localizedTitle: "Swipe")
        let receiver = try windowID()
        PendingRoute.shared.enqueue(.storage, window: "other-window")
        XCTAssertEqual(try deliver(item, to: ShortcutSceneDelegate()), [true])
        XCTAssertNil(PendingRoute.shared.link, "A shortcut must not reach the queue every window reads")
        XCTAssertEqual(PendingRoute.shared.consume(window: "other-window"), .storage)
        XCTAssertEqual(PendingRoute.shared.consume(window: receiver), .swipe)
    }

    func testUnknownShortcutDoesNotReplacePendingRoute() throws {
        let delegate = ShortcutSceneDelegate()
        let window = try windowID()
        PendingRoute.shared.enqueue(.activity, window: window)
        let item = UIApplicationShortcutItem(type: "other.app.swipe", localizedTitle: "Swipe")
        XCTAssertEqual(try deliver(item, to: delegate), [false])
        XCTAssertEqual(PendingRoute.shared.consume(window: window), .activity)
    }
}
