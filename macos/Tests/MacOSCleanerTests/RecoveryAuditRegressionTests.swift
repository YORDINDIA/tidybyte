import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

final class RecoveryAuditRegressionTests: XCTestCase {
    private func makeUndo(source: URL?, destination: URL, action: ActionType = .move) -> UndoRecord {
        UndoRecord(
            id: UUID().uuidString, operationLogID: UUID().uuidString, inverseAction: action,
            restoreURL: destination, trashURL: source, validUntil: nil, status: .available
        )
    }

    private func makeLog(_ undo: UndoRecord, before: [String: String] = [:], after: [String: String]) -> OperationLog {
        OperationLog(
            id: undo.operationLogID, plannedActionID: "plan", operationType: undo.inverseAction,
            beforeState: before, afterState: after, executorVersion: "1", result: "succeeded", error: nil, timestamp: Date()
        )
    }

    func testReplayDoesNotDowngradeSuccessfulHistoryOrHideActualRestoreLocation() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let service = UndoManagerService(store: store, memory: MemoryEngine(store: store), trash: FixtureTrash())
        let source = root.appendingPathComponent("organized.txt")
        let destination = root.appendingPathComponent("original.txt")
        let actual = root.appendingPathComponent("original-restored-1.txt")
        try Data("user".utf8).write(to: destination)
        try Data("original".utf8).write(to: source)
        let undo = makeUndo(source: source, destination: destination)
        try await store.saveUndoRecord(undo)

        let restored = try await service.restore(undo)
        XCTAssertEqual(restored.restoreURL?.path, actual.path)
        do {
            _ = try await service.restore(undo)
            XCTFail("Stale available record must be refused.")
        } catch UndoManagerServiceError.undoUnavailable {}
        let rows = try await store.loadUndoRecords(operationLogID: undo.operationLogID)
        XCTAssertEqual(rows.first?.status, .restored)
        XCTAssertEqual(rows.first?.restoreURL?.path, actual.path)
        XCTAssertEqual(try Data(contentsOf: actual), Data("original".utf8))
        XCTAssertEqual(try Data(contentsOf: destination), Data("user".utf8))
    }

    func testCorruptMoveIdentityIsNotTreatedAsAnUnrecordedLegacyIdentity() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let service = UndoManagerService(store: store, memory: MemoryEngine(store: store), trash: FixtureTrash())
        let source = root.appendingPathComponent("organized.txt")
        let destination = root.appendingPathComponent("original.txt")
        try Data("unverified".utf8).write(to: source)
        let undo = makeUndo(source: source, destination: destination)
        try await store.saveOperationLog(makeLog(undo, after: ["moved_identity": "invalid"]))
        try await store.saveUndoRecord(undo)
        do {
            _ = try await service.restore(undo)
            XCTFail("An unreadable identity must fail closed.")
        } catch UndoManagerServiceError.trashArtifactIdentityUnknown {}
        XCTAssertEqual(try Data(contentsOf: source), Data("unverified".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path))
    }

    func testUndoTagKeepsSubsequentFinderRemovalsAndAdditions() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let service = UndoManagerService(store: store, memory: MemoryEngine(store: store), trash: FixtureTrash())
        let file = root.appendingPathComponent("tagged.txt")
        try Data().write(to: file)
        let undo = makeUndo(source: nil, destination: file, action: .tag)
        try await store.saveOperationLog(makeLog(undo, before: ["tags": "old"], after: ["tags": "old,tidy"]))
        try await store.saveUndoRecord(undo)
        // Finder user independently removed "old" and added "mine".
        try FinderTagHelper.write(["mine", "tidy"], to: file)
        _ = try await service.restore(undo)
        XCTAssertEqual(try FinderTagHelper.read(from: file), ["mine"])
    }

    func testScreenshotHistoryRefusesUnknownOrUnrelatedFileIdentity() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let service = ScreenshotRenameService(store: store)
        let file = root.appendingPathComponent("titled.png")
        let other = root.appendingPathComponent("unrelated.png")
        let original = root.appendingPathComponent("IMG001.png")
        try Data("target".utf8).write(to: file)
        try Data("other".utf8).write(to: other)
        var record = ScreenshotRenameRecord(
            originalURL: original, currentURL: file, originalFileName: original.lastPathComponent,
            newFileName: file.lastPathComponent, namingStyle: .titleCase, source: .tidyUp
        )
        do {
            _ = try await service.undo(record: record)
            XCTFail("History without identity must not rename a file.")
        } catch ScreenshotRenameError.identityMismatch {}
        let identity = try XCTUnwrap(FileArtifactIdentity.capture(at: file))
        record.deviceID = identity.deviceID
        record.inodeID = identity.inodeID
        do {
            _ = try await service.learnFromManualRename(record: record, newURL: other)
            XCTFail("Must not transfer history to an unrelated inode.")
        } catch ScreenshotRenameError.identityMismatch {}
        let examples = try await store.loadStyleExamples()
        XCTAssertTrue(examples.isEmpty)
        XCTAssertEqual(try Data(contentsOf: file), Data("target".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: original.path))
    }

    func testAlreadyUndoneScreenshotCannotBeRenamedFromHistoryAgain() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let service = ScreenshotRenameService(store: store)
        let file = root.appendingPathComponent("IMG001.png")
        try Data("original".utf8).write(to: file)
        let identity = try XCTUnwrap(FileArtifactIdentity.capture(at: file))
        let record = ScreenshotRenameRecord(
            originalURL: file, currentURL: file, originalFileName: file.lastPathComponent,
            newFileName: "former.png", deviceID: identity.deviceID, inodeID: identity.inodeID,
            namingStyle: .titleCase, source: .tidyUp, status: .reverted
        )
        do {
            _ = try await service.learnAndRenameInApp(record: record, newUserTitle: "No")
            XCTFail("A reverted entry must not be resurrected by editing history.")
        } catch ScreenshotRenameError.alreadyReverted {}
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        let examples = try await store.loadStyleExamples()
        XCTAssertTrue(examples.isEmpty)
    }
}

extension RecoveryAuditRegressionTests {
    private func preview(for url: URL, title: String) -> TidyUpCandidate {
        TidyUpCandidate(url: url, currentFileName: url.lastPathComponent, proposedTitle: title, proposedFileName: title + ".png")
    }

    @MainActor
    func testPartialPreviewBatchRefreshesHistoryAndLeavesReplacementUntouched() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let model = ScreenshotRenameModel(store: store, defaults: defaults)
        let first = root.appendingPathComponent("IMG_1010.png")
        let second = root.appendingPathComponent("IMG_2020.png")
        try Data("one".utf8).write(to: first)
        try Data("two".utf8).write(to: second)
        let candidates = [preview(for: first, title: "Approved"), preview(for: second, title: "Old preview")]
        try FileManager.default.moveItem(at: second, to: root.appendingPathComponent("held.png"))
        try Data("new".utf8).write(to: second)
        model.pendingTidyUp = TidyUpScanSummary(folderURL: root, candidates: candidates, skippedWellNamedCount: 0)
        await model.applyPendingTidyUp()
        XCTAssertNotNil(model.errorMessage)
        XCTAssertEqual(model.history.map(\.newFileName), ["Approved.png"])
        XCTAssertEqual(try Data(contentsOf: second), Data("new".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: root.appendingPathComponent("Old preview.png").path))
    }

    func testChangedInPlaceAndCancelledPreviewDoNotRename() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let service = ScreenshotRenameService(store: store)
        let file = root.appendingPathComponent("IMG_4444.png")
        try Data("old".utf8).write(to: file)
        let old = preview(for: file, title: "Outdated")
        try Data("new longer contents".utf8).write(to: file)
        do {
            _ = try await service.applyTidyUpCandidates([old], style: .titleCase)
            XCTFail("In-place edits invalidate the preview.")
        } catch ScreenshotRenameError.identityMismatch {}
        let fresh = preview(for: file, title: "Cancelled")
        let task = Task {
            withUnsafeCurrentTask { $0?.cancel() }
            return try await service.applyTidyUpCandidates([fresh], style: .titleCase)
        }
        do {
            _ = try await task.value
            XCTFail("A cancelled batch must not process the first candidate.")
        } catch is CancellationError {}
        let history = try await store.loadScreenshotRenames()
        XCTAssertTrue(history.isEmpty)
        XCTAssertEqual(try Data(contentsOf: file), Data("new longer contents".utf8))
    }

    @MainActor
    func testUndoBatchReportsFailedItemAndKeepsSuccessfulUndoVisible() async throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: root) }
        let store = try SQLiteStore.inMemory()
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let service = ScreenshotRenameService(store: store)
        let model = ScreenshotRenameModel(store: store, defaults: defaults, renameService: service)
        let first = root.appendingPathComponent("IMG_1111.png")
        let second = root.appendingPathComponent("IMG_2222.png")
        try Data("one".utf8).write(to: first)
        try Data("two".utf8).write(to: second)
        let records = try await service.applyTidyUpCandidates(
            [preview(for: first, title: "One"), preview(for: second, title: "Two")], style: .titleCase
        )
        let batch = try XCTUnwrap(records.first?.batchID)
        let unavailable = try XCTUnwrap(records.last?.currentURL)
        try FileManager.default.moveItem(at: unavailable, to: root.appendingPathComponent("elsewhere.png"))
        await model.undoBatch(batch)
        XCTAssertNotNil(model.errorMessage)
        XCTAssertNil(model.lastStatusText)
        XCTAssertEqual(model.history.filter { $0.status == .reverted }.map(\.originalFileName), [first.lastPathComponent])
        XCTAssertEqual(try Data(contentsOf: first), Data("one".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: second.path))
    }
}
