import XCTest
@testable import Tidybyte

/// A journal writer that succeeds for a set number of saves, then fails.
final class OrganizeWriteBudget: @unchecked Sendable {
    private let lock = NSLock()
    private var remaining: Int

    init(allowing saves: Int) {
        remaining = saves
    }

    func write(_ data: Data, to url: URL) throws {
        lock.lock()
        defer { lock.unlock() }
        guard remaining > 0 else { throw CocoaError(.fileWriteNoPermission) }
        remaining -= 1
        try data.write(to: url, options: .atomic)
    }
}

final class AlbumWriteChunkTests: XCTestCase {
    private var directory: URL!
    private let runId = UUID()

    override func setUpWithError() throws {
        directory = organizeTestDirectory()
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func ids(_ count: Int, _ prefix: String = "a") -> [String] {
        (0..<count).map { "\(prefix)\($0)" }
    }

    private func newItem(_ key: String, _ title: String, _ assetIds: [String],
                         excluded: [String] = []) -> OrganizeWritePlan.Item {
        OrganizeWritePlan.Item(groupKey: key, kind: .trip, title: title, target: .newAlbum,
                               assetIds: assetIds, excludedIds: excluded)
    }

    private func existingItem(_ key: String, albumId: String, title: String, _ assetIds: [String]) -> OrganizeWritePlan.Item {
        OrganizeWritePlan.Item(groupKey: key, kind: .trip, title: title,
                               target: .existing(albumId: albumId, title: title),
                               assetIds: assetIds, excludedIds: [])
    }

    /// A journal with its run started. The first `laterSaves` saves after that succeed.
    private func startedJournal(laterSaves: Int = .max) async throws -> OrganizeJournal {
        let budget = OrganizeWriteBudget(allowing: laterSaves == .max ? .max : laterSaves + 1)
        let journal = OrganizeJournal(directory: directory, write: { data, url in
            try budget.write(data, to: url)
        })
        try await journal.startRun(id: runId, at: Date())
        return journal
    }

    private func service(_ library: OrganizeTestLibrary, _ journal: OrganizeJournal,
                         hooks: OrganizeTestHooks = OrganizeTestHooks()) -> AlbumWriteService {
        AlbumWriteService(library: library, journal: journal, hooks: hooks, retryDelay: .zero)
    }

    private func plan(_ items: [OrganizeWritePlan.Item], useFolder: Bool = false) -> OrganizeWritePlan {
        OrganizeWritePlan(items: items, useFolder: useFolder)
    }

    private func run(_ service: AlbumWriteService, _ plan: OrganizeWritePlan) async -> AlbumWriteService.Outcome {
        await service.run(runId: runId, plan: plan, folderId: nil, progress: { _ in })
    }

    // MARK: - Stop

    func testAStopRequestedBeforeTheRunIsHonoredAndNothingIsCreated() async throws {
        let photos = ids(3)
        let library = OrganizeTestLibrary()
        await library.setAssets(Set(photos))
        let journal = try await startedJournal()
        let writer = service(library, journal)
        await writer.requestStop()

        let outcome = await run(writer, plan([newItem("trip.a", "Trip", photos)]))

        XCTAssertEqual(outcome.stopReason, .requested)
        XCTAssertEqual(outcome.createdAlbums, 0)
        let calls = await library.calls
        XCTAssertEqual(calls, [])
    }

    // MARK: - Chunking

    func testChunksAreFiveHundredFiveHundredAndTheRest() {
        let chunks = AlbumWriteService.chunks(Array(0..<1234), size: 500)
        XCTAssertEqual(chunks.map(\.count), [500, 500, 234])
        XCTAssertEqual(chunks.flatMap { $0 }, Array(0..<1234))
        XCTAssertEqual(AlbumWriteService.chunks([Int](), size: 500), [])
    }

    func testOneThousandTwoHundredThirtyFourPhotosGoInThreeChangesAndThreeJournalSteps() async throws {
        let photos = ids(1234)
        let library = OrganizeTestLibrary()
        await library.setAssets(Set(photos))
        let hooks = OrganizeTestHooks()
        let journal = try await startedJournal()
        let writer = service(library, journal, hooks: hooks)

        let outcome = await run(writer, plan([newItem("trip.a", "Trip", photos)]))

        let sizes = await library.addCallSizes
        XCTAssertEqual(sizes, [500, 500, 234])
        XCTAssertEqual(outcome.addedPhotos, 1234)
        XCTAssertEqual(outcome.createdAlbums, 1)
        XCTAssertNil(outcome.stopReason)
        let snapshot1 = await journal.newestRun
        let run = try XCTUnwrap(snapshot1)
        let addSteps = run.ops.filter { if case .add = $0.kind { return true } else { return false } }
        XCTAssertEqual(addSteps.count, 3)
        XCTAssertEqual(run.addedByAlbum.values.reduce(0) { $0 + $1.count }, 1234)
        let begins = await hooks.begins
        let ends = await hooks.ends
        XCTAssertEqual(begins, 1)
        XCTAssertEqual(ends, 1)
    }

    // MARK: - Existing members and missing photos

    func testMembersAlreadyInTheAlbumAreSkippedAndNotJournaled() async throws {
        let photos = ids(20)
        let library = OrganizeTestLibrary()
        await library.setAssets(Set(photos))
        await library.seedAlbum("beach", title: "Beach", members: Set(photos.prefix(10)))
        let journal = try await startedJournal()
        let writer = service(library, journal)

        let outcome = await run(writer, plan([existingItem("beach.key", albumId: "beach", title: "Beach", photos)]))

        let value4 = await library.addCallSizes

        XCTAssertEqual(value4, [10])
        XCTAssertEqual(outcome.addedPhotos, 10)
        XCTAssertEqual(outcome.updatedAlbums, 1)
        let snapshot2 = await journal.newestRun
        let run = try XCTUnwrap(snapshot2)
        XCTAssertEqual(run.addedByAlbum["beach"], Array(photos[10...]))
    }

    func testAnAlbumThatAlreadyHoldsEverythingWritesNothing() async throws {
        let photos = ids(5)
        let library = OrganizeTestLibrary()
        await library.setAssets(Set(photos))
        await library.seedAlbum("beach", title: "Beach", members: Set(photos))
        let journal = try await startedJournal()

        let outcome = await run(service(library, journal), plan([existingItem("beach.key", albumId: "beach", title: "Beach", photos)]))

        let value5 = await library.addCallSizes

        XCTAssertEqual(value5, [])
        XCTAssertEqual(outcome.updatedAlbums, 0)
        XCTAssertEqual(outcome.linked.map(\.albumId), ["beach"])
    }

    func testPhotosNoLongerInTheLibraryAreCountedAndExcludedPhotosNeverWritten() async throws {
        let photos = ids(12)
        let library = OrganizeTestLibrary()
        await library.setAssets(Set(photos.dropLast(2)))
        let journal = try await startedJournal()
        let item = newItem("trip.a", "Trip", photos, excluded: [photos[0]])

        let outcome = await run(service(library, journal), plan([item]))

        XCTAssertEqual(outcome.skippedMissing, 2)
        XCTAssertEqual(outcome.addedPhotos, 9)
        let members = await library.albumMembers(ofAlbumTitled: "Trip")
        XCTAssertFalse(members.contains(photos[0]))
    }

    func testANewAlbumWithNothingLeftToAddIsNotCreated() async throws {
        let photos = ids(3)
        let library = OrganizeTestLibrary()
        let journal = try await startedJournal()

        let outcome = await run(service(library, journal), plan([newItem("trip.a", "Trip", photos)]))

        let albumCount = await library.albumCount
        XCTAssertEqual(albumCount, 0)
        XCTAssertEqual(outcome.createdAlbums, 0)
        XCTAssertEqual(outcome.skippedMissing, 3)
    }

    // MARK: - Decline, retry, failure limit, stop

    func testADeclinedPromptStopsTheRunWithAPartialResult() async throws {
        let library = OrganizeTestLibrary()
        let a = ids(10, "a"), b = ids(10, "b"), c = ids(10, "c")
        await library.setAssets(Set(a + b + c))
        await library.seedAlbum("A", title: "A", members: [])
        await library.seedAlbum("B", title: "B", members: [])
        await library.seedAlbum("C", title: "C", members: [])
        await library.setAddScript([nil, PhotoServiceError.userDeclined()])
        let journal = try await startedJournal()

        let outcome = await run(service(library, journal), plan([
            existingItem("a", albumId: "A", title: "A", a),
            existingItem("b", albumId: "B", title: "B", b),
            existingItem("c", albumId: "C", title: "C", c),
        ]))

        XCTAssertEqual(outcome.stopReason, .declined)
        XCTAssertEqual(outcome.addedPhotos, 10)
        XCTAssertEqual(outcome.failedGroups, [])
        let value6 = await library.addAttempts
        XCTAssertEqual(value6, 2)
        let value7 = await library.addCallSizes
        XCTAssertEqual(value7, [10])
        let snapshot3 = await journal.newestRun
        let run = try XCTUnwrap(snapshot3)
        XCTAssertTrue(run.ops.contains { $0.status == .failed })
    }

    func testAFailedChangeIsRetriedOnceThenItsAlbumFailsAndTheRunContinues() async throws {
        let library = OrganizeTestLibrary()
        let big = ids(600, "x"), small = ids(10, "y")
        await library.setAssets(Set(big + small))
        await library.seedAlbum("big", title: "Big", members: [])
        await library.seedAlbum("small", title: "Small", members: [])
        // Both attempts on the first chunk of "Big" fail.
        let failure = PhotoServiceError.albumChangeFailed
        await library.setAddScript([failure, failure])
        let journal = try await startedJournal()

        let outcome = await run(service(library, journal), plan([
            existingItem("big", albumId: "big", title: "Big", big),
            existingItem("small", albumId: "small", title: "Small", small),
        ]))

        XCTAssertEqual(outcome.failedGroups.map(\.title), ["Big"])
        XCTAssertEqual(outcome.addedPhotos, 10)
        XCTAssertEqual(outcome.updatedAlbums, 1)
        XCTAssertNil(outcome.stopReason)
        let attempts = await library.addAttempts
        XCTAssertEqual(attempts, 3)
    }

    func testThreeFailedAlbumsInARowStopTheRun() async throws {
        let library = OrganizeTestLibrary()
        let photos = ids(40)
        await library.setAssets(Set(photos))
        let letters = ["A", "B", "C", "D"]
        for letter in letters {
            await library.seedAlbum(letter, title: letter, members: [])
        }
        // Two attempts for each of the first three albums: the call and its one retry.
        await library.setAddScript(Array(repeating: PhotoServiceError.albumChangeFailed as Error?, count: 6))
        let journal = try await startedJournal()
        let items = letters.enumerated().map { index, letter in
            existingItem(letter, albumId: letter, title: letter, Array(photos[(index * 10)..<((index + 1) * 10)]))
        }

        let outcome = await run(service(library, journal), plan(items))

        XCTAssertEqual(outcome.stopReason, .consecutiveFailures)
        XCTAssertEqual(outcome.failedGroups.map(\.title), ["A", "B", "C"])
        let attempts = await library.addAttempts
        XCTAssertEqual(attempts, 6)
        let sizes = await library.addCallSizes
        XCTAssertEqual(sizes, [])
    }

    func testRequestStopLetsTheCurrentChangeFinishAndWritesNothingMore() async throws {
        let library = OrganizeTestLibrary()
        let photos = ids(1200)
        await library.setAssets(Set(photos))
        let journal = try await startedJournal()
        let writer = service(library, journal)
        await library.setAddHook { attempt in
            if attempt == 1 { await writer.requestStop() }
        }

        let outcome = await run(writer, plan([newItem("trip.a", "Trip", photos)]))

        XCTAssertEqual(outcome.stopReason, .requested)
        let value8 = await library.addCallSizes
        XCTAssertEqual(value8, [500])
        XCTAssertEqual(outcome.addedPhotos, 500)
    }

    func testAFailedJournalSaveStopsBeforeTheChangeRuns() async throws {
        let library = OrganizeTestLibrary()
        let photos = ids(10)
        await library.setAssets(Set(photos))
        await library.seedAlbum("A", title: "A", members: [])
        let journal = try await startedJournal(laterSaves: 0)

        let outcome = await run(service(library, journal), plan([existingItem("a", albumId: "A", title: "A", photos)]))

        XCTAssertEqual(outcome.stopReason, .journalUnavailable)
        let value9 = await library.addAttempts
        XCTAssertEqual(value9, 0)
        XCTAssertEqual(outcome.addedPhotos, 0)
    }
}
