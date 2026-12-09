import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

extension MacAppScanTests {
    func testRelaunchRestoresPopulatedScanDespiteLaterEmptyScanAndUnrelatedSnapshot() async throws {
        let (model, store) = try makeModel()
        let folder = URL(fileURLWithPath: "/fixture", isDirectory: true)
        var populated = ScanSession(scanType: .selectedFolders, rootURLs: [folder], permissionsSnapshot: "test", status: .completed)
        populated.completedAt = Date()
        let file = FileRecord(scanSessionID: populated.id, url: folder.appendingPathComponent("a"), kind: .regularFile,
                              sizeBytes: 32, source: .local)
        try await store.saveScanSession(populated)
        try await store.saveFileRecords([file])
        let previousPlan = Plan.empty(sessionID: populated.id)
        try await store.savePlan(previousPlan)
        let empty = ScanSession(scanType: .selectedFolders, rootURLs: [folder], permissionsSnapshot: "test", status: .completed)
        try await store.saveScanSession(empty)
        try await store.saveStorageSnapshot(StorageSnapshot(
            id: empty.id, createdAt: Date(), totalBytes: 0,
            bytesByCategory: [:], bytesByRootPath: [:], bytesByProject: [:], removedBytesThroughApp: 0))

        await model.restoreLastSession()

        XCTAssertEqual(model.plan?.id, previousPlan.id)
        XCTAssertEqual(model.outcome?.session.id, populated.id)
        XCTAssertEqual(model.outcome?.snapshot.totalBytes, 32)
        XCTAssertEqual(model.outcome?.snapshot.bytesByRootPath[folder.path], 32)
    }

    func testRelaunchDoesNotPublishWhileForegroundScanOwnsWorkspace() async throws {
        let (model, store) = try makeModel()
        let root = URL(fileURLWithPath: "/fixture", isDirectory: true)
        let session = ScanSession(scanType: .selectedFolders, rootURLs: [root], permissionsSnapshot: "test", status: .completed)
        try await store.saveScanSession(session)
        let file = FileRecord(
            scanSessionID: session.id, url: root.appendingPathComponent("a"), kind: .regularFile, sizeBytes: 3, source: .local)
        try await store.saveFileRecords([file])
        model.isScanning = true
        await model.restoreLastSession()
        XCTAssertNil(model.outcome)
        XCTAssertNil(model.plan)
    }

    func testScanUsesRootsCapturedAtButtonPress() async throws {
        let (model, store) = try makeModel()
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        try Data([42]).write(to: root.appendingPathComponent("sample.txt"))
        model.selectedFolders = [root]
        model.runScan()
        model.selectedFolders = [root.appendingPathComponent("not-selected-at-click")]
        try await waitUntil { !model.isScanning }
        let outcome = try XCTUnwrap(model.outcome)
        XCTAssertEqual(outcome.session.rootURLs.map(\.standardizedFileURL), [root.standardizedFileURL])
        let persisted = try await store.storageSnapshot(id: outcome.session.id)
        XCTAssertEqual(persisted?.totalBytes, outcome.snapshot.totalBytes)
    }

    func testRepeatedStopRetainsPartialResult() async throws {
        let (model, _) = try makeModel()
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        model.selectedFolders = [root]
        model.runScan()
        model.stopScan()
        model.stopScan()
        try await waitUntil { !model.isScanning }
        XCTAssertEqual(model.outcome?.wasCancelled, true)
    }

    func testRegularFileCannotBecomeAScanFolder() throws {
        let (model, _) = try makeModel()
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("not-a-folder")
        try Data().write(to: file)
        model.addScanFolder(file)
        XCTAssertTrue(model.selectedFolders.isEmpty)
        XCTAssertNotNil(model.errorMessage)
    }

    func testDefaultFallbackStoresDoNotSharePreviousLaunchData() async throws {
        struct NoPrimary: Error {}
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let first = AppViewModel.resolveStore(primary: { throw NoPrimary() }, temporaryDirectory: root)
        try await first.store.saveCleanupState("first launch", key: "fixture")
        let second = AppViewModel.resolveStore(primary: { throw NoPrimary() }, temporaryDirectory: root)
        let persisted = try await second.store.loadCleanupState(String.self, key: "fixture")
        let firstURL = await first.store.databaseFileURL()
        let secondURL = await second.store.databaseFileURL()
        XCTAssertNotEqual(firstURL, secondURL)
        XCTAssertNil(persisted)
        XCTAssertFalse(second.store.allowsFileMutations)
        await first.store.close()
        await second.store.close()
    }
}
