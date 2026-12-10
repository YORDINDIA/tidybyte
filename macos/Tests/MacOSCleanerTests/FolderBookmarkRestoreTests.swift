import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

@MainActor
final class FolderBookmarkRestoreTests: XCTestCase {
    private func makeModel(defaults: UserDefaults) throws -> AppViewModel {
        let store = try SQLiteStore.inMemory()
        let memory = MemoryEngine(store: store)
        return AppViewModel(
            store: store,
            keychain: KeychainStore(inMemory: true),
            memory: memory,
            orchestrator: ScanOrchestrator(store: store, memory: memory),
            executor: TestFixtures.makeExecutor(store: store),
            undoService: UndoManagerService(store: store, memory: memory),
            reportGenerator: ReportGenerator(store: store),
            notifications: NotificationScheduler(),
            planner: PlannerAgent(),
            defaults: defaults
        )
    }

    private struct TestFolders {
        let root: URL
        let folderA: URL
        let folderB: URL
        let folderC: URL
    }

    private func makeFolders() throws -> TestFolders {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("tb-bookmark-\(UUID().uuidString)", isDirectory: true)
        let folderA = root.appendingPathComponent("a", isDirectory: true)
        let folderB = root.appendingPathComponent("missing-b", isDirectory: true)
        let folderC = root.appendingPathComponent("c", isDirectory: true)
        try FileManager.default.createDirectory(at: folderA, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: folderC, withIntermediateDirectories: true)
        return TestFolders(root: root, folderA: folderA, folderB: folderB, folderC: folderC)
    }

    private func paths(_ urls: [URL]) -> [String] {
        urls.map { $0.resolvingSymlinksInPath().path }
    }

    /// A folder whose bookmark cannot be created must stay selected after a relaunch.
    /// Before the fix, the saved bookmarks lost one entry and the restore dropped that folder.
    func testFolderWithoutBookmarkSurvivesRelaunch() async throws {
        let folders = try makeFolders()
        let (root, folderA, folderB, folderC) = (folders.root, folders.folderA, folders.folderB, folders.folderC)
        defer { try? FileManager.default.removeItem(at: root) }

        let defaults = makeIsolatedDefaults()
        let first = try makeModel(defaults: defaults)
        first.selectedMode = .selectedFolders
        first.selectedFolders = [folderA, folderB, folderC]
        first.saveSettings()

        let relaunched = try makeModel(defaults: defaults)
        relaunched.resolveSavedBookmarksAsync()
        try await Task.sleep(for: .milliseconds(500))

        XCTAssertEqual(
            paths(relaunched.selectedFolders),
            paths([folderA, folderB, folderC])
        )
    }

    /// Older builds saved fewer bookmarks than paths. The selection must stay as saved,
    /// but the bookmark that does resolve must still be activated for sandbox access.
    func testLegacyBookmarkCountKeepsSelectionAndTracksUsableBookmark() async throws {
        let folders = try makeFolders()
        let (root, folderA, folderB, folderC) = (folders.root, folders.folderA, folders.folderB, folders.folderC)
        defer { try? FileManager.default.removeItem(at: root) }

        let bookmarkA = try folderA.bookmarkData(
            options: .withSecurityScope, includingResourceValuesForKeys: nil, relativeTo: nil
        )
        let defaults = makeIsolatedDefaults()
        defaults.set([bookmarkA], forKey: SettingsKey.selectedFolderBookmarks.rawValue)
        defaults.set(
            [folderA, folderB, folderC].map { $0.standardizedFileURL.path },
            forKey: AutoScanSettingsKey.selectedFolderPaths.rawValue
        )

        let relaunched = try makeModel(defaults: defaults)
        relaunched.resolveSavedBookmarksAsync()
        try await Task.sleep(for: .milliseconds(500))

        XCTAssertEqual(
            paths(relaunched.selectedFolders),
            paths([folderA, folderB, folderC])
        )
        XCTAssertTrue(
            paths(relaunched.activeSecurityScopedURLs).contains(folderA.resolvingSymlinksInPath().path),
            "A usable bookmark must be tracked even when the lists cannot be paired"
        )
    }
}
