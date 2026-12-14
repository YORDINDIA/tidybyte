import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class HomeScreenShortcutTests: XCTestCase {
    private func deliver(_ item: UIApplicationShortcutItem) throws -> [Bool] {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        var results: [Bool] = []
        ShortcutSceneDelegate().windowScene(scene, performActionFor: item) { results.append($0) }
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
        let previous = PendingRoute.shared.link
        defer { PendingRoute.shared.link = previous }
        for (entry, destination) in zip(entries, destinations) {
            let type = try XCTUnwrap(entry["UIApplicationShortcutItemType"])
            let title = try XCTUnwrap(entry["UIApplicationShortcutItemTitle"])
            let symbol = try XCTUnwrap(entry["UIApplicationShortcutItemIconSymbolName"])
            XCTAssertNotNil(UIImage(systemName: symbol))
            let item = UIApplicationShortcutItem(type: type, localizedTitle: title)
            XCTAssertEqual(try deliver(item), [true])
            XCTAssertEqual(PendingRoute.shared.consume(), destination)
            XCTAssertNil(PendingRoute.shared.consume())
        }
    }

    func testUnknownShortcutDoesNotReplacePendingRoute() throws {
        let previous = PendingRoute.shared.link
        defer { PendingRoute.shared.link = previous }
        PendingRoute.shared.link = .activity
        let item = UIApplicationShortcutItem(type: "other.app.swipe", localizedTitle: "Swipe")
        XCTAssertEqual(try deliver(item), [false])
        XCTAssertEqual(PendingRoute.shared.consume(), .activity)
    }
}
