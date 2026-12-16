import XCTest
@testable import Tidybyte

/// Library state for reconciliation and undo tests. Folder ids map to child album ids.
private actor JournalTestLibrary: OrganizeLibraryReading {
    var albums: [String: Set<String>] = [:]
    var folders: [String: Set<String>] = [:]

    func organizeMemberIds(albumId: String) -> Set<String>? { albums[albumId] }
    func organizeChildIds(folderId: String) -> Set<String>? { folders[folderId] }

    func setAlbum(_ id: String, _ members: Set<String>) { albums[id] = members }
    func setFolder(_ id: String, _ children: Set<String>) { folders[id] = children }
}

final class OrganizeJournalTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appending(path: "journal-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func run(_ ops: [OrganizeJournalOp]) -> OrganizeJournalRun {
        OrganizeJournalRun(id: UUID(), startedAt: Date(timeIntervalSince1970: 0), ops: ops)
    }

    private func op(_ kind: OrganizeJournalOp.Kind, _ status: OrganizeJournalOp.Status = .done) -> OrganizeJournalOp {
        OrganizeJournalOp(id: UUID(), kind: kind, status: status)
    }

    // MARK: - Reconciliation

    func testPendingAddSettlesToThePlannedIdsThatAreNowInTheAlbum() async throws {
        let library = JournalTestLibrary()
        await library.setAlbum("beach", ["a", "b", "user"])
        let pending = op(.add(albumId: "beach", addedIds: ["a", "b", "c"]), .pending)
        let journal = OrganizeJournal(directory: directory)
        try await journal.startRun(id: UUID(), at: Date())
        let snapshot1 = await journal.newestRun
        let runId = try XCTUnwrap(snapshot1?.id)
        _ = try await journal.appendPending(runId: runId, [pending.kind])
        await journal.reconcile(against: library)

        let snapshot2 = await journal.newestRun

        let settled = try XCTUnwrap(snapshot2?.ops.first)
        XCTAssertEqual(settled.status, .done)
        XCTAssertEqual(settled.kind, .add(albumId: "beach", addedIds: ["a", "b"]))
    }

    func testPendingAddToAMissingAlbumFails() async throws {
        let library = JournalTestLibrary()
        let journal = OrganizeJournal(directory: directory)
        try await journal.startRun(id: UUID(), at: Date())
        let snapshot3 = await journal.newestRun
        let runId = try XCTUnwrap(snapshot3?.id)
        _ = try await journal.appendPending(runId: runId, [.add(albumId: "gone", addedIds: ["a"])])
        await journal.reconcile(against: library)

        let snapshot4 = await journal.newestRun

        let settled = try XCTUnwrap(snapshot4?.ops.first)
        XCTAssertEqual(settled.status, .failed)
    }

    func testPendingAlbumWithoutAnIdIsFailedAndLeftInPlace() async throws {
        let library = JournalTestLibrary()
        let journal = OrganizeJournal(directory: directory)
        try await journal.startRun(id: UUID(), at: Date())
        let snapshot5 = await journal.newestRun
        let runId = try XCTUnwrap(snapshot5?.id)
        _ = try await journal.appendPending(runId: runId, [.album(title: "Trip", id: nil)])
        await journal.reconcile(against: library)

        let snapshot6 = await journal.newestRun

        let settled = try XCTUnwrap(snapshot6?.ops.first)
        XCTAssertEqual(settled.status, .failed)
    }

    func testPendingAlbumWithAnIdSettlesByExistence() async throws {
        let library = JournalTestLibrary()
        await library.setAlbum("made", [])
        let journal = OrganizeJournal(directory: directory)
        try await journal.startRun(id: UUID(), at: Date())
        let snapshot7 = await journal.newestRun
        let runId = try XCTUnwrap(snapshot7?.id)
        _ = try await journal.appendPending(runId: runId, [.album(title: "Trip", id: "made"), .album(title: "Gone", id: "gone")])
        await journal.reconcile(against: library)

        let snapshot8 = await journal.newestRun

        let statuses = try XCTUnwrap(snapshot8?.ops.map(\.status))
        XCTAssertEqual(statuses, [.done, .failed])
    }

    // MARK: - Undo planning

    func testUndoRemovesOnlyRecordedPhotosFromAlbumsTheRunDidNotCreate() {
        let added = run([op(.add(albumId: "beach", addedIds: ["a", "b"]))])
        let plan = OrganizeUndoPlanner.plan(run: added, albumMembers: ["beach": ["a", "b", "c", "user"]], folderChildIds: nil)
        XCTAssertEqual(plan.removals, [.init(albumId: "beach", assetIds: ["a", "b"])])
        XCTAssertEqual(plan.albumsUpdated, 1)
        XCTAssertEqual(plan.photosToRemove, 2)
        XCTAssertEqual(plan.albumsToDelete, [])
    }

    func testCreatedAlbumWithUserPhotosIsKeptAndCountedAsKept() {
        let r = run([
            op(.album(title: "Trip", id: "trip")),
            op(.add(albumId: "trip", addedIds: ["a", "b"])),
        ])
        let plan = OrganizeUndoPlanner.plan(run: r, albumMembers: ["trip": ["a", "b", "user"]], folderChildIds: nil)
        XCTAssertEqual(plan.albumsKept, ["trip"])
        XCTAssertEqual(plan.albumsToDelete, [])
        XCTAssertEqual(plan.removals, [.init(albumId: "trip", assetIds: ["a", "b"])])
        XCTAssertEqual(plan.albumsUpdated, 0)
    }

    func testCreatedAlbumThatIsEmptyAfterRemovalIsDeleted() {
        let r = run([
            op(.album(title: "Trip", id: "trip")),
            op(.add(albumId: "trip", addedIds: ["a"])),
        ])
        let plan = OrganizeUndoPlanner.plan(run: r, albumMembers: ["trip": ["a"]], folderChildIds: nil)
        XCTAssertEqual(plan.albumsToDelete, ["trip"])
        XCTAssertEqual(plan.albumsKept, [])
    }

    func testFolderIsDeletedOnlyWhenTheRunCreatedItAndItIsEmptyAfterwards() {
        let r = run([
            op(.folder(id: "folder")),
            op(.album(title: "Trip", id: "trip")),
        ])
        let empty = OrganizeUndoPlanner.plan(run: r, albumMembers: ["trip": []], folderChildIds: ["trip"])
        XCTAssertEqual(empty.folderToDelete, "folder")

        let userAlbumInside = OrganizeUndoPlanner.plan(run: r, albumMembers: ["trip": ["x"]],
                                                       folderChildIds: ["trip", "user-album"])
        XCTAssertNil(userAlbumInside.folderToDelete)
        XCTAssertEqual(userAlbumInside.albumsKept, ["trip"])
    }

    func testFolderTheRunDidNotCreateIsNeverDeleted() {
        let r = run([op(.album(title: "Trip", id: "trip"))])
        let plan = OrganizeUndoPlanner.plan(run: r, albumMembers: ["trip": []], folderChildIds: [])
        XCTAssertNil(plan.folderToDelete)
    }

    func testPendingAndFailedStepsAreNotUndone() {
        let r = run([
            op(.add(albumId: "beach", addedIds: ["a"]), .pending),
            op(.add(albumId: "beach", addedIds: ["b"]), .failed),
        ])
        let plan = OrganizeUndoPlanner.plan(run: r, albumMembers: ["beach": ["a", "b"]], folderChildIds: nil)
        XCTAssertEqual(plan.removals, [])
        XCTAssertEqual(plan.photosToRemove, 0)
    }

    // MARK: - Persistence

    func testOnlyTheNewestRunIsKept() async throws {
        let journal = OrganizeJournal(directory: directory)
        let first = UUID()
        let second = UUID()
        try await journal.startRun(id: first, at: Date())
        try await journal.startRun(id: second, at: Date())
        let newest = await journal.newestRun?.id
        XCTAssertEqual(newest, second)
    }

    func testRunSurvivesReopening() async throws {
        let journal = OrganizeJournal(directory: directory)
        let id = UUID()
        try await journal.startRun(id: id, at: Date(timeIntervalSince1970: 500))
        let reopened = OrganizeJournal(directory: directory)
        let newest = await reopened.newestRun
        XCTAssertEqual(newest?.id, id)
        XCTAssertEqual(newest?.startedAt, Date(timeIntervalSince1970: 500))
    }

    func testFailedPendingWriteThrowsAndAddsNoStep() async throws {
        struct Full: Error {}
        let journal = OrganizeJournal(directory: directory, write: { data, url in
            try data.write(to: url, options: .atomic)
        })
        try await journal.startRun(id: UUID(), at: Date())
        let failing = OrganizeJournal(directory: directory, write: { _, _ in throw Full() })
        let snapshot9 = await journal.newestRun
        let id = try XCTUnwrap(snapshot9?.id)
        do {
            _ = try await failing.appendPending(runId: id, [.folder(id: nil)])
            XCTFail("A failed save must throw")
        } catch {
            XCTAssertTrue(error is Full)
        }
        let opCount = await failing.newestRun?.ops.count
        XCTAssertEqual(opCount, 0)
    }

    func testNewerJournalVersionIsReadOnlyAndNeverOverwritten() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "journal.json")
        let future = Data(#"{"version": 3, "runs": ["later shape"]}"#.utf8)
        try future.write(to: file)

        let journal = OrganizeJournal(directory: directory)
        let isReadOnly = await journal.isReadOnly
        XCTAssertTrue(isReadOnly)
        do {
            try await journal.startRun(id: UUID(), at: Date())
            XCTFail("A read-only journal must not save")
        } catch {
            XCTAssertEqual(error as? OrganizeStoreError, .readOnly)
        }
        XCTAssertEqual(try Data(contentsOf: file), future)
    }

    func testCorruptJournalIsBackedUpAndStartsEmpty() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "journal.json")
        let garbage = Data("{ broken".utf8)
        try garbage.write(to: file)

        let journal = OrganizeJournal(directory: directory)
        let newest = await journal.newestRun
        XCTAssertNil(newest)
        XCTAssertEqual(try Data(contentsOf: file.appendingPathExtension("bak")), garbage)
    }
}
