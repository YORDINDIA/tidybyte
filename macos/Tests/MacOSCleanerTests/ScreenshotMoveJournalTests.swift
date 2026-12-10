import Foundation
@testable import MacOSCleanerCore
import XCTest

final class ScreenshotMoveJournalTests: XCTestCase {
    private enum Failure: Error { case interrupted }

    private func intent(in folder: URL, target: String = "Finished.png") throws -> ScreenshotMoveIntent {
        let from = folder.appendingPathComponent("Original.png")
        let to = folder.appendingPathComponent(target)
        try Data("fixture".utf8).write(to: from)
        let identity = try XCTUnwrap(FileArtifactIdentity.capture(at: from))
        let parent = try XCTUnwrap(FileArtifactIdentity.capture(at: folder))
        let record = ScreenshotRenameRecord(originalURL: from, currentURL: to, originalFileName: from.lastPathComponent,
                                            newFileName: to.lastPathComponent, deviceID: identity.deviceID, inodeID: identity.inodeID,
                                            namingStyle: .titleCase, source: .tidyUp)
        let example = StyleLearningExample(suggestedTitle: "Original", userChosenTitle: "Finished")
        return try ScreenshotMoveIntent(from: from, parent: parent, birth: ScreenshotFileBirth.capture(at: from),
                                        restoredCreation: nil, previous: nil, result: record, example: example)
    }

    func testPostMoveFailureReopensAndFinalizesHistoryAndExampleOnce() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appendingPathComponent("test.sqlite")
        let store = try SQLiteStore(databaseURL: url)
        let move = try intent(in: folder)
        try await store.prepareScreenshotMove(move)
        do {
            try await store.executeScreenshotMove(move) {
                try FileManager.default.moveItem(at: move.from, to: move.result.currentURL)
                throw Failure.interrupted
            }
            XCTFail("Expected fault after successful move")
        } catch Failure.interrupted {}
        await store.close()
        let reopened = try SQLiteStore(databaseURL: url)
        for _ in 0..<2 {
            let history = try await reopened.loadScreenshotRenames()
            let examples = try await reopened.loadStyleExamples()
            XCTAssertEqual(history.map(\.id), [move.result.id])
            XCTAssertEqual(examples.map(\.id), [try XCTUnwrap(move.example).id])
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: move.from.path))
        XCTAssertEqual(try Data(contentsOf: move.result.currentURL), Data("fixture".utf8))
    }

    func testRealSQLiteFailureAfterHistoryInsertRollsBackThenRecovers() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = try SQLiteStore(databaseURL: folder.appendingPathComponent("test.sqlite"))
        let move = try intent(in: folder)
        try await store.prepareScreenshotMove(move)
        try await store.execute("""
            CREATE TEMP TRIGGER fail_style BEFORE INSERT ON screenshot_style_examples
            BEGIN SELECT RAISE(ABORT, 'simulated storage failure'); END
            """, values: [])
        do {
            try await store.executeScreenshotMove(move) {
                try FileManager.default.moveItem(at: move.from, to: move.result.currentURL)
            }
            XCTFail("Expected database error")
        } catch is DatabaseError {}
        let uncommitted = try await store.selectJSON("SELECT json FROM screenshot_renames", values: [], as: ScreenshotRenameRecord.self)
        XCTAssertTrue(uncommitted.isEmpty)
        try await store.execute("DROP TRIGGER fail_style", values: [])
        let history = try await store.loadScreenshotRenames()
        let styles = try await store.loadStyleExamples()
        XCTAssertEqual(history.count, 1)
        XCTAssertEqual(styles.count, 1)
    }

    func testCompetingWriterCannotDiscardAnotherLiveIntent() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appendingPathComponent("test.sqlite")
        let first = try SQLiteStore(databaseURL: url)
        let other = try SQLiteStore(databaseURL: url)
        let move = try intent(in: folder)
        try await first.prepareScreenshotMove(move)
        do {
            try await other.prepareScreenshotMove(move)
            XCTFail("Second writer must not replace a live intent")
        } catch let error as POSIXError { XCTAssertEqual(error.code, .EBUSY) }
        do {
            try await other.clearScreenshotHistory()
            XCTFail("Reset must not supersede a live writer")
        } catch let error as POSIXError { XCTAssertEqual(error.code, .EBUSY) }
        try await first.executeScreenshotMove(move) {
            try FileManager.default.moveItem(at: move.from, to: move.result.currentURL)
        }
        let history = try await other.loadScreenshotRenames()
        XCTAssertEqual(history.map(\.id), [move.result.id])
    }

    func testConfirmedExitedWriterBeforeMoveClearsOnlyMetadata() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = try SQLiteStore(databaseURL: folder.appendingPathComponent("test.sqlite"))
        var old = try intent(in: folder)
        // Simulate PID reuse by recording a different start time than the live process.
        old.ownerStart = -1
        try await store.prepareScreenshotMove(old)
        try await store.clearScreenshotHistory()
        XCTAssertEqual(try Data(contentsOf: old.from), Data("fixture".utf8))
        XCTAssertFalse(FileManager.default.fileExists(atPath: old.result.currentURL.path))
    }

    func testChangedBirthAtDestinationDoesNotAdoptSameInode() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = try SQLiteStore(databaseURL: folder.appendingPathComponent("test.sqlite"))
        let move = try intent(in: folder)
        try await store.prepareScreenshotMove(move)
        try FileManager.default.moveItem(at: move.from, to: move.result.currentURL)
        try FileManager.default.setAttributes([.creationDate: Date(timeIntervalSince1970: 1_000_000_000)],
                                              ofItemAtPath: move.result.currentURL.path)
        XCTAssertNotEqual(try ScreenshotFileBirth.capture(at: move.result.currentURL), move.birth)
        do {
            try await store.reconcileScreenshotMove()
            XCTFail("Matching inode alone is not proof of identity")
        } catch ScreenshotRenameError.identityMismatch {}
        XCTAssertEqual(try Data(contentsOf: move.result.currentURL), Data("fixture".utf8))
    }

    func testHistoryReaderCannotFinalizeLiveNoOpBeforeExecutingWriter() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appendingPathComponent("test.sqlite")
        let writer = try SQLiteStore(databaseURL: url)
        let reader = try SQLiteStore(databaseURL: url)
        let move = try intent(in: folder, target: "Original.png")
        try await writer.prepareScreenshotMove(move)
        let before = try await reader.loadScreenshotRenames()
        XCTAssertTrue(before.isEmpty)
        try await writer.executeScreenshotMove(move) { XCTFail("No-op must not move a file") }
        let after = try await reader.loadScreenshotRenames()
        XCTAssertEqual(after.map(\.id), [move.result.id])
    }

    func testUnrequestedThirdSpellingDoesNotFinalizeHistory() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = try SQLiteStore(databaseURL: folder.appendingPathComponent("test.sqlite"))
        let move = try intent(in: folder)
        try await store.prepareScreenshotMove(move)
        try FileManager.default.moveItem(at: move.from, to: folder.appendingPathComponent("fINISHED.png"))
        do {
            _ = try await store.loadScreenshotRenames()
            XCTFail("Third spelling must not be attributed to this move")
        } catch ScreenshotRenameError.identityMismatch {}
        XCTAssertEqual(try Data(contentsOf: folder.appendingPathComponent("fINISHED.png")), Data("fixture".utf8))
    }

    func testCaseOnlyRecoveryUsesActualDirectorySpelling() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = try SQLiteStore(databaseURL: folder.appendingPathComponent("test.sqlite"))
        let move = try intent(in: folder, target: "original.png")
        try await store.prepareScreenshotMove(move)
        let before = try await store.loadScreenshotRenames()
        XCTAssertTrue(before.isEmpty)
        // Use an intermediate fixture name so the external change works on either volume type.
        let intermediate = folder.appendingPathComponent("case-intermediate.png")
        try FileManager.default.moveItem(at: move.from, to: intermediate)
        try FileManager.default.moveItem(at: intermediate, to: move.result.currentURL)
        let after = try await store.loadScreenshotRenames()
        XCTAssertEqual(after.map(\.id), [move.result.id])
    }

    func testAmbiguousHardlinksRetainIntentAcrossFullResetAndNeverMove() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = try SQLiteStore(databaseURL: folder.appendingPathComponent("test.sqlite"))
        let move = try intent(in: folder)
        try await store.prepareScreenshotMove(move)
        try FileManager.default.linkItem(at: move.from, to: move.result.currentURL)
        do {
            try await store.deleteAllData()
            XCTFail("Ambiguous file evidence must survive reset")
        } catch ScreenshotRenameError.identityMismatch {}
        XCTAssertTrue(FileManager.default.fileExists(atPath: move.from.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: move.result.currentURL.path))
        try FileManager.default.removeItem(at: move.from)
        let history = try await store.loadScreenshotRenames()
        XCTAssertEqual(history.map(\.id), [move.result.id])
    }
}
