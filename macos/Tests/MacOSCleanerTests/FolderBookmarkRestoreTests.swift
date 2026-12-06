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

    /// A folder whose bookmark cannot be created must stay selected after a relaunch.
    /// Before the fix, the saved bookmarks lost one entry and the restore dropped that folder.
    func testFolderWithoutBookmarkSurvivesRelaunch() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("tb-bookmark-\(UUID().uuidString)", isDirectory: true)
        let folderA = root.appendingPathComponent("a", isDirectory: true)
        let folderB = root.appendingPathComponent("missing-b", isDirectory: true)
        let folderC = root.appendingPathComponent("c", isDirectory: true)
        try FileManager.default.createDirectory(at: folderA, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: folderC, withIntermediateDirectories: true)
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
            relaunched.selectedFolders.map { $0.resolvingSymlinksInPath().path },
            [folderA, folderB, folderC].map { $0.resolvingSymlinksInPath().path }
        )
    }
}
