import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class HomeScreenShortcutTests: XCTestCase {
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
        for (entry, destination) in zip(entries, destinations) {
            let type = try XCTUnwrap(entry["UIApplicationShortcutItemType"])
            let title = try XCTUnwrap(entry["UIApplicationShortcutItemTitle"])
            let symbol = try XCTUnwrap(entry["UIApplicationShortcutItemIconSymbolName"])
            XCTAssertNotNil(UIImage(systemName: symbol))
            let item = UIApplicationShortcutItem(type: type, localizedTitle: title)
            XCTAssertEqual(try deliver(item, to: delegate), [true])
            XCTAssertEqual(delegate.pendingShortcut.consume(), destination)
            XCTAssertNil(delegate.pendingShortcut.consume())
        }
    }

    func testShortcutStaysInTheReceivingWindow() throws {
        let first = ShortcutSceneDelegate()
        let second = ShortcutSceneDelegate()
        let bundleID = try XCTUnwrap(Bundle.main.bundleIdentifier)
        let item = UIApplicationShortcutItem(type: "\(bundleID).swipe", localizedTitle: "Swipe")
        first.pendingShortcut.link = .storage
        XCTAssertEqual(try deliver(item, to: second), [true])
        XCTAssertEqual(first.pendingShortcut.consume(), .storage)
        XCTAssertEqual(second.pendingShortcut.consume(), .swipe)
    }

    func testUnknownShortcutDoesNotReplacePendingRoute() throws {
        let delegate = ShortcutSceneDelegate()
        delegate.pendingShortcut.link = .activity
        let item = UIApplicationShortcutItem(type: "other.app.swipe", localizedTitle: "Swipe")
        XCTAssertEqual(try deliver(item, to: delegate), [false])
        XCTAssertEqual(delegate.pendingShortcut.consume(), .activity)
    }
}
