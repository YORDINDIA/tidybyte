import Foundation
import XCTest

@testable import MacOSCleanerCore

final class TemporaryMutationHistoryTests: XCTestCase {
    func testFallbackCanScanAndStoreSessionStateButCannotApplyApprovedActions() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: "TemporaryHistory-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("note.txt")
        let destination = root.appendingPathComponent("renamed.txt")
        let contents = Data("keep me".utf8)
        try contents.write(to: file)
        let store = try SQLiteStore.inMemory(allowsFileMutations: false)
        var scope = ReviewScope()
        scope.roots = [root]
        let items = try await ReviewInventory(access: FolderAccess(store: store)).scan(scope) { _ in }
        XCTAssertEqual(items.map(\.name), ["note.txt"])
        try await store.saveCleanupState("session only", key: "fallback-test")
        let sessionState = try await store.loadCleanupState(String.self, key: "fallback-test")
        XCTAssertEqual(sessionState, "session only")

        let record = FileRecord(scanSessionID: "test", url: file, kind: .regularFile, sizeBytes: 7, source: .local)
        let action = PlannedAction(
            id: "rename", planID: "test", actionType: .rename,
            targets: [record.id], destination: destination, status: .approved,
            risk: .low, confidence: 1, reason: "test", userDecision: .approved,
            executedAt: nil, findingID: nil
        )
        let summary = await TestFixtures.makeExecutor(store: store)
            .execute(actions: [action], filesByID: [record.id: record])
        XCTAssertEqual(summary.failedActionIDs, Set([action.id]))
        XCTAssertEqual(summary.failures, [DatabaseError.durableHistoryUnavailable.localizedDescription])
        XCTAssertTrue(summary.logs.isEmpty)
        XCTAssertTrue(summary.undoRecords.isEmpty)
        XCTAssertEqual(try Data(contentsOf: file), contents)
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path))
    }

    func testFallbackCannotMoveRestoreOrRenameFromHistory() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: "TemporaryRestore-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let source = root.appendingPathComponent("IMG_1001.png")
        let destination = root.appendingPathComponent("Restored.png")
        let contents = Data("fixture".utf8)
        try contents.write(to: source)
        let store = try SQLiteStore.inMemory(allowsFileMutations: false)
        let undo = UndoRecord(
            id: "undo", operationLogID: "log", inverseAction: .move, restoreURL: destination,
            trashURL: source, validUntil: nil, status: .available
        )
        let undoService = UndoManagerService(store: store, memory: MemoryEngine(store: store))
        let result = await undoService.restoreBatchDetailed([undo])
        XCTAssertTrue(result.restored.isEmpty)
        XCTAssertEqual(result.failures.first?.errorDescription, DatabaseError.durableHistoryUnavailable.localizedDescription)

        let rename = ScreenshotRenameService(store: store)
        do {
            _ = try await rename.renameFile(
                at: source, toFileName: destination.lastPathComponent, style: .titleCase, source: .autoWatch
            )
            XCTFail("A fallback database must not rename files.")
        } catch {
            guard case DatabaseError.durableHistoryUnavailable = error else {
                return XCTFail("Unexpected failure: \(error)")
            }
        }
        XCTAssertEqual(try Data(contentsOf: source), contents)
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path))
    }

    func testFallbackRejectsEveryPhotoMutationBeforeTheProvider() async throws {
        let store = try SQLiteStore.inMemory(allowsFileMutations: false)
        let photos = MutationSpy()
        let executor = ReviewExecutor(store: store, access: FolderAccess(store: store), photos: photos)
        let item = ReviewItem(id: "photo", source: .photos("fixture"), name: "Photo", kind: .image, bytes: 10)
        let trash = await executor.apply(ReviewDecision(item: item, choice: .trash), tool: .swipe, operationID: "delete")
        let compressed = await executor.compress(item, settings: CleanupSettings()) { _ in }
        let component = await executor.keepPhotoResource(item, index: 0)
        let still = await executor.convertLivePhotoToStill(item)
        let batch = await executor.convertLivePhotosToStills([item], deleteOriginals: false)
        XCTAssertEqual(batch.count, 1)
        for event in [trash, compressed, component, still] + batch {
            XCTAssertEqual(event.state, .failed)
            XCTAssertEqual(event.error, DatabaseError.durableHistoryUnavailable.localizedDescription)
        }
        let calls = await photos.calls
        XCTAssertEqual(calls, 0)
        let activity = try await store.cleanupActivity()
        XCTAssertTrue(activity.isEmpty)
    }

    func testInAppRenameRefusesAReplacementAtTheRecordedPath() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: "StaleScreenshot-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let original = root.appendingPathComponent("IMG_1002.png")
        try Data("original".utf8).write(to: original)
        let store = try SQLiteStore.inMemory()
        let service = ScreenshotRenameService(store: store)
        let record = try await service.renameFile(
            at: original, toFileName: "Existing.png", style: .titleCase, source: .autoWatch
        )
        let preserved = root.appendingPathComponent("Preserved.png")
        try FileManager.default.moveItem(at: record.currentURL, to: preserved)
        let replacement = Data("different file".utf8)
        try replacement.write(to: record.currentURL)
        do {
            _ = try await service.learnAndRenameInApp(record: record, newUserTitle: "Unsafe change")
            XCTFail("The replacement is not the screenshot in rename history.")
        } catch {
            guard case ScreenshotRenameError.identityMismatch = error else {
                return XCTFail("Unexpected failure: \(error)")
            }
        }
        XCTAssertEqual(try Data(contentsOf: record.currentURL), replacement)
        XCTAssertEqual(try Data(contentsOf: preserved), Data("original".utf8))
        let examples = try await store.loadStyleExamples(limit: 20)
        XCTAssertTrue(examples.isEmpty)
    }
}

private actor MutationSpy: PhotoMutationService {
    private(set) var calls = 0

    private func unexpected() -> DatabaseError {
        calls += 1
        return .databaseUnavailable
    }

    func previewURL(for item: ReviewItem) async throws -> URL { throw unexpected() }
    func localURLs(for item: ReviewItem) async throws -> [URL] { throw unexpected() }
    func export(_ item: ReviewItem, to folder: URL) async throws -> [URL] { throw unexpected() }
    func replace(_ item: ReviewItem, with url: URL, kind: MediaKind) async throws -> String { throw unexpected() }
    func delete(_ item: ReviewItem) async throws { throw unexpected() }
}
