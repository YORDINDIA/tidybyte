import Foundation
@testable import MacOSCleanerCore
import XCTest

final class PathSelectionPropertyTests: XCTestCase {
    func testSelectionTotalsMatchProperAncestorOracleForEverySubset() {
        let shapes: [(String, FileKind)] = [
            ("/", .directory), ("/Users/test/group", .directory), ("/Users/test/group/data", .regularFile),
            ("/Users/test/group.bundle", .package), ("/Users/test/group.bundle/data", .regularFile),
            ("/Users/test/group2", .regularFile), ("/Users/test/group/नमस्ते", .regularFile)
        ]
        let records = shapes.enumerated().map { index, shape in
            var record = TestFixtures.makeFileRecord(id: String(index), path: shape.0, sizeBytes: Int64(1 << index))
            record.kind = shape.1
            return record
        }
        for mask in 0..<(1 << shapes.count) {
            let selected = records.enumerated().compactMap { mask & (1 << $0.offset) == 0 ? nil : $0.element }
            let expected = selected.filter { target in
                !selected.contains { folder in
                    let base = folder.url.pathComponents
                    let path = target.url.pathComponents
                    return (folder.kind == .directory || folder.kind == .package)
                        && path.count > base.count && path.starts(with: base)
                }
            }.reduce(Int64(0)) { $0 + $1.sizeBytes }
            for order in [selected, Array(selected.reversed())] {
                XCTAssertEqual(ReclaimableBytes.total(for: order) { record, _ in record.sizeBytes }, expected, "mask \(mask)")
            }
        }
    }

    func testZeroSizedSelectedFolderGetsItsDescendantTotalAtEveryDepth() async {
        let planner = PlannerAgent()
        let child = TestFixtures.makeFileRecord(id: "leaf", path: "/Users/test/card", sizeBytes: 41)
        for path in ["/", "/Users", "/Users/test"] {
            var folder = TestFixtures.makeFileRecord(id: "folder", path: path, sizeBytes: 0)
            folder.kind = .directory
            let records = [folder, child]
            let recommendations = records.map {
                TestFixtures.makeRecommendation(id: $0.id, targetID: $0.id, action: .move, risk: .low)
            }
            let plan = await planner.makePlan(
                sessionID: "scan", recommendations: recommendations,
                filesByID: Dictionary(uniqueKeysWithValues: records.map { ($0.id, $0) }))
            XCTAssertEqual(plan.estimatedReclaimableBytes, child.sizeBytes, path)
        }
    }

    func testStoredFolderQueryReturnsExactlyItsOwnSubtree() async throws {
        let directory = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        for (index, pragma) in SQLiteEncodingFixtures.pragmas.enumerated() {
            let url = directory.appendingPathComponent("encoded-\(index).sqlite")
            SQLiteEncodingFixtures.initialize(at: url, pragma: pragma)
            try await checkSubtreeQueries(in: SQLiteStore(databaseURL: url))
        }
    }

    func testLookupMatchesTheSpellingReturnedByTheFilesystem() async throws {
        let directory = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let requested = directory.appendingPathComponent("café")
        try FileManager.default.createDirectory(at: requested, withIntermediateDirectories: true)
        try Data().write(to: requested.appendingPathComponent("item"))
        let urls = try FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: nil)
        let onDisk = try XCTUnwrap(urls.first)
        let file = TestFixtures.makeFileRecord(id: "item", path: onDisk.appendingPathComponent("item").path, sizeBytes: 0)
        let store = try SQLiteStore.inMemory()
        try await store.saveFileRecords([file])
        for spelling in [requested.path, onDisk.path, requested.standardizedFileURL.path] {
            let result = try await store.loadFileRecords(matchingPrefix: spelling)
            XCTAssertEqual(result.map(\.id), [file.id])
        }
    }

    private func checkSubtreeQueries(in store: SQLiteStore) async throws {
        let names = ["a", "A", "a0", "a%", "a_", "%", "_", "a b", "é", "文件", "aįwrong"]
        let roots = names.map { "/Users/test/" + $0 }
        let paths = roots.flatMap { root in [root] + names.map { root + "/" + $0 } }
        let records = paths.enumerated().map {
            TestFixtures.makeFileRecord(id: String($0.offset), path: $0.element, sizeBytes: 1)
        }
        try await store.saveFileRecords(records)
        let invalid = try await store.loadFileRecords(matchingPrefix: "/Users/test/a\0suffix")
        XCTAssertTrue(invalid.isEmpty)
        for root in roots + ["/", "/absent"] {
            let components = URL(fileURLWithPath: root).pathComponents
            let expected = records.filter { $0.url.pathComponents.starts(with: components) }.map(\.id)
            for suffix in ["", "/", "//"] {
                let result = try await store.loadFileRecords(matchingPrefix: root + suffix)
                XCTAssertEqual(result.map(\.id), expected, root + suffix)
            }
        }
    }
}
