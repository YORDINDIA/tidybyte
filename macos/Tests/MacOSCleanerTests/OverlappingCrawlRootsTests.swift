import Foundation
@testable import MacOSCleanerCore
import XCTest

final class OverlappingCrawlRootsTests: XCTestCase {
    func testRepeatedAndOverlappingRootsVisitEachNormalEntryOnlyOnceInEitherOrder() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let direct = root.appendingPathComponent("Direct", isDirectory: true)
        let deep = root.appendingPathComponent("Outer/Inner", isDirectory: true)
        let nested = try UserStoryFixtures.writeFile("Outer/Inner/note.txt", in: root, data: Data(repeating: 1, count: 7))
        _ = try UserStoryFixtures.writeFile("Outer/file.txt", in: root, data: Data(repeating: 2, count: 3))
        _ = try UserStoryFixtures.writeFile("Direct/leaf.txt", in: root, data: Data(repeating: 3, count: 11))
        _ = try UserStoryFixtures.writeFile("Outer/Inner-sibling/other.txt", in: root, data: Data(repeating: 4, count: 5))
        for roots in [[root, direct, deep, root], [deep, direct, root, deep]] {
            let outcome = await FileCrawler().crawl(rootURLs: roots, sessionID: "nested")
            let paths = outcome.files.map(\.displayPath)
            XCTAssertEqual(paths.count, Set(paths).count)
            XCTAssertTrue(paths.contains(nested.standardizedFileURL.path))
            XCTAssertEqual(outcome.files.reduce(0) { $0 + $1.sizeBytes }, 26)
        }
    }

    func testExplicitRootInsideRolledFolderRetainsDetailWithoutCountingBytesTwice() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let rollup = root.appendingPathComponent("Project/node_modules", isDirectory: true)
        let chosen = rollup.appendingPathComponent("chosen", isDirectory: true)
        let kept = try UserStoryFixtures.writeFile("Project/node_modules/chosen/note.txt", in: root, data: Data(repeating: 8, count: 7))
        _ = try UserStoryFixtures.writeFile("Project/node_modules/rest/other.txt", in: root, data: Data(repeating: 9, count: 4))
        let outcome = await FileCrawler().crawl(rootURLs: [chosen, root], sessionID: "rolled")
        let paths = outcome.files.map(\.displayPath)
        let aggregate = try XCTUnwrap(outcome.files.first { $0.displayPath == rollup.standardizedFileURL.path })
        XCTAssertEqual(aggregate.sizeBytes, 4)
        XCTAssertTrue(paths.contains(kept.standardizedFileURL.path))
        XCTAssertEqual(paths.count, Set(paths).count)
        XCTAssertEqual(outcome.files.reduce(0) { $0 + $1.sizeBytes }, 11)
    }

    func testOverlappingSelectionsStillRefuseProtectedRootsAndDoNotFollowSymlinks() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        let outside = try TestFixtures.makeTemporaryDirectory()
        defer {
            try? FileManager.default.removeItem(at: root)
            try? FileManager.default.removeItem(at: outside)
        }
        let protected = root.appendingPathComponent(".ssh", isDirectory: true)
        _ = try UserStoryFixtures.writeFile(".ssh/fixture.txt", in: root)
        _ = try UserStoryFixtures.writeFile("outside.txt", in: outside)
        let link = root.appendingPathComponent("link", isDirectory: false)
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: outside)
        let outcome = await FileCrawler().crawl(rootURLs: [root, protected, link], sessionID: "bounds")
        XCTAssertFalse(outcome.files.contains { $0.fileName == "fixture.txt" || $0.fileName == "outside.txt" })
        XCTAssertEqual(outcome.files.filter { $0.fileName == "link" && $0.kind == .symlink }.count, 1)
        XCTAssertEqual(outcome.skippedRootNotices.count, 1)
    }
}
