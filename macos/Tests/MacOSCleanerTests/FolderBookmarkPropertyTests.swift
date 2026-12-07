import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

@MainActor
final class FolderBookmarkPropertyTests: XCTestCase {
    private let bookmarkKey = SettingsKey.selectedFolderBookmarks.rawValue
    private let pathsKey = AutoScanSettingsKey.selectedFolderPaths.rawValue

    private func model(_ defaults: UserDefaults) throws -> AppViewModel {
        let store = try SQLiteStore.inMemory()
        let memory = MemoryEngine(store: store)
        return AppViewModel(
            store: store, keychain: KeychainStore(inMemory: true), memory: memory,
            orchestrator: ScanOrchestrator(store: store, memory: memory),
            executor: TestFixtures.makeExecutor(store: store),
            undoService: UndoManagerService(store: store, memory: memory),
            reportGenerator: ReportGenerator(store: store),
            notifications: NotificationScheduler(), planner: PlannerAgent(), defaults: defaults
        )
    }

    private func fixtureRoot() throws -> URL {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        addTeardownBlock { try FileManager.default.removeItem(at: root) }
        return root
    }

    private func pathNames(_ urls: [URL]) -> [String] {
        urls.map { $0.resolvingSymlinksInPath().path }
    }

    private func bookmark(_ folder: URL) throws -> Data {
        try folder.bookmarkData(options: .withSecurityScope, includingResourceValuesForKeys: nil, relativeTo: nil)
    }

    func testBookmarkSaveAndRestoreKeepsEveryPositionAcrossMissingFolderSubsets() async throws {
        let root = try fixtureRoot()
        let defaults = makeIsolatedDefaults()
        let writer = try model(defaults)
        let reader = try model(defaults)
        writer.selectedMode = .selectedFolders
        for mask in 0..<8 {
            let folders = (0..<3).map { root.appendingPathComponent("mask-\(mask)/folder-\($0)", isDirectory: true) }
            for index in folders.indices where mask & (1 << index) != 0 {
                try FileManager.default.createDirectory(at: folders[index], withIntermediateDirectories: true)
            }
            for order in [[0, 1, 2], [1, 2, 0], [2, 0, 1]] {
                let selection = order.map { folders[$0] }
                writer.selectedFolders = selection
                writer.saveSettings()
                let stored = try XCTUnwrap(defaults.array(forKey: bookmarkKey) as? [Data])
                XCTAssertEqual(stored.count, selection.count)
                for (folder, data) in zip(selection, stored) {
                    // A bookmark can sometimes be created even for a missing
                    // URL. Check the result Foundation supplied on this volume.
                    XCTAssertEqual(data.isEmpty, (try? bookmark(folder)) == nil)
                }
                reader.loadSettings()
                await reader.resolveSavedBookmarksAsync()?.value
                XCTAssertEqual(pathNames(reader.selectedFolders), pathNames(selection))
                reader.stopAllSecurityScopedAccess()
            }
        }
    }

    func testLegacyBookmarkLayoutsTrackUsableFoldersAndPairOnlyEqualCounts() async throws {
        let root = try fixtureRoot()
        let defaults = makeIsolatedDefaults()
        let reader = try model(defaults)
        let saved = ["a", "b", "c"].map { root.appendingPathComponent($0, isDirectory: true) }
        let moved = ["new-c", "new-a", "new-c", "new-b"].map { root.appendingPathComponent($0, isDirectory: true) }
        for folder in moved {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        }
        let usable = try moved.map(bookmark)
        for count in 0...4 {
            for mask in 0..<(1 << count) {
                let valid = (0..<count).filter { mask & (1 << $0) != 0 }
                let entries = (0..<count).map { valid.contains($0) ? usable[$0] : Data([0xFF]) }
                defaults.set(saved.map(\.path), forKey: pathsKey)
                defaults.set(entries, forKey: bookmarkKey)
                reader.loadSettings()
                await reader.resolveSavedBookmarksAsync()?.value
                var expected = saved
                if count == saved.count {
                    expected = []
                    for index in saved.indices {
                        let folder = valid.contains(index) ? moved[index] : saved[index]
                        if !expected.contains(folder) { expected.append(folder) }
                    }
                }
                XCTAssertEqual(pathNames(reader.selectedFolders), pathNames(expected), "count \(count), mask \(mask)")
                let tracked = pathNames(reader.activeSecurityScopedURLs)
                let expectedScopes = Set(pathNames(valid.map { moved[$0] }))
                XCTAssertEqual(Set(tracked), expectedScopes)
                XCTAssertEqual(tracked.count, expectedScopes.count)
                reader.stopAllSecurityScopedAccess()
            }
        }
    }

    func testQueuedBookmarkRestoreCannotOvertakeANewerFolderSelection() async throws {
        let root = try fixtureRoot()
        let defaults = makeIsolatedDefaults()
        let reader = try model(defaults)
        let folders = ["a", "b", "c"].map { root.appendingPathComponent($0, isDirectory: true) }
        for folder in folders { try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true) }
        for original in [[folders[0]], [folders[0], folders[1]]] {
            for replacement in [[], [folders[2]], Array(original.reversed()) + [folders[2]]] {
                defaults.set(original.map(\.path), forKey: pathsKey)
                defaults.set(try original.map(bookmark), forKey: bookmarkKey)
                reader.loadSettings()
                let pending = try XCTUnwrap(reader.resolveSavedBookmarksAsync())
                reader.selectedFolders = replacement
                reader.saveSettings()
                await pending.value
                XCTAssertEqual(pathNames(reader.selectedFolders), pathNames(replacement))
                XCTAssertEqual(defaults.stringArray(forKey: pathsKey), replacement.map { $0.standardizedFileURL.path })
                XCTAssertTrue(reader.activeSecurityScopedURLs.isEmpty)
            }
        }
    }
}
