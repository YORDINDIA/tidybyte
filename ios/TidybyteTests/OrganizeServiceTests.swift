import XCTest
@testable import Tidybyte

/// In-memory stand-in for the PhotoKit layer. Calls are logged in `calls`.
/// A script makes the next calls of one kind fail, in order. An empty script succeeds.
actor OrganizeTestLibrary: OrganizePhotoKit {
    private struct Album {
        var title: String
        var members: Set<String>
        var folderId: String?
    }

    private struct Folder {
        var title: String
        var children: Set<String>
    }

    private var albums: [String: Album] = [:]
    private var folders: [String: Folder] = [:]
    private var assets: Set<String> = []
    private var nextId = 0
    private var addScript: [Error?] = []
    private var createScript: [Error?] = []
    private var deleteScript: [Error?] = []
    private var addHook: (@Sendable (Int) async -> Void)?

    /// Write calls in order, as "<verb>:<target>:<detail>".
    private(set) var calls: [String] = []
    /// Successful add calls, one entry per chunk.
    private(set) var addCalls: [[String]] = []
    /// Every add attempt, failed ones included.
    private(set) var addAttempts = 0

    var addCallSizes: [Int] { addCalls.map(\.count) }
    var albumCount: Int { albums.count }
    var albumTitles: [String] { albums.values.map(\.title).sorted() }
    var folderTitles: [String] { folders.values.map(\.title).sorted() }

    // MARK: - Setup and inspection

    func setAssets(_ ids: Set<String>) { assets = ids }

    func seedAlbum(_ id: String, title: String, members: Set<String>) {
        albums[id] = Album(title: title, members: members, folderId: nil)
    }

    func setAddScript(_ script: [Error?]) { addScript = script }
    func setCreateScript(_ script: [Error?]) { createScript = script }
    func setDeleteScript(_ script: [Error?]) { deleteScript = script }

    /// Runs before each add attempt, with the attempt number (1 for the first).
    func setAddHook(_ hook: @escaping @Sendable (Int) async -> Void) { addHook = hook }

    func albumMembers(ofAlbumTitled title: String) -> Set<String> {
        albums.values.first { $0.title == title }?.members ?? []
    }

    func resetCalls() { calls = [] }

    /// Simulates an edit made outside TidyByte: photos added to an album.
    func userAdds(_ ids: Set<String>, toAlbumTitled title: String) {
        guard let id = albums.first(where: { $0.value.title == title })?.key else { return }
        albums[id]?.members.formUnion(ids)
    }

    /// Simulates the user deleting an album outside TidyByte.
    func userDeletesAlbum(titled title: String) {
        guard let id = albums.first(where: { $0.value.title == title })?.key else { return }
        if let folderId = albums[id]?.folderId { folders[folderId]?.children.remove(id) }
        albums.removeValue(forKey: id)
    }

    // MARK: - OrganizeLibraryReading

    func organizeMemberIds(albumId: String) async -> Set<String>? { albums[albumId]?.members }
    func organizeChildIds(folderId: String) async -> Set<String>? { folders[folderId]?.children }

    // MARK: - OrganizePhotoKit

    func organizeTargetAlbums() async -> [OrganizeTargetAlbum] {
        albums.map { OrganizeTargetAlbum(id: $0.key, title: $0.value.title, memberIds: $0.value.members) }
            .sorted { $0.id < $1.id }
    }

    func organizeAlbumTitles() async -> [String] { albums.values.map(\.title) }

    func existingIds(_ ids: [String]) async -> Set<String> { Set(ids).intersection(assets) }

    func addToAlbum(assetIdentifiers: [String], albumIdentifier: String) async throws {
        addAttempts += 1
        let attempt = addAttempts
        if let addHook { await addHook(attempt) }
        if let failure = nextFailure(&addScript) { throw failure }
        guard albums[albumIdentifier] != nil else { throw PhotoServiceError.albumNotFound }
        albums[albumIdentifier]?.members.formUnion(assetIdentifiers)
        addCalls.append(assetIdentifiers)
        calls.append("add:\(albumIdentifier):\(assetIdentifiers.count)")
    }

    func removeFromAlbum(assetIdentifiers: [String], albumIdentifier: String) async throws {
        guard albums[albumIdentifier] != nil else { throw PhotoServiceError.albumNotFound }
        albums[albumIdentifier]?.members.subtract(assetIdentifiers)
        calls.append("remove:\(albumIdentifier):\(assetIdentifiers.count)")
    }

    func organizeFindFolder(id: String?, title: String) async -> String? {
        if let id, folders[id] != nil { return id }
        return folders.first { $0.value.title == title }?.key
    }

    func createOrganizeAlbums(titles: [String], folderTitle: String?,
                              existingFolderId: String?) async throws -> OrganizeAlbumCreation {
        if let failure = nextFailure(&createScript) { throw failure }
        var folderId: String?
        var createdFolder = false
        if let folderTitle {
            if let existingFolderId, folders[existingFolderId] != nil {
                folderId = existingFolderId
            } else {
                let id = newId("folder")
                folders[id] = Folder(title: folderTitle, children: [])
                folderId = id
                createdFolder = true
            }
        }
        var albumIds: [String] = []
        for title in titles {
            let id = newId("album")
            albums[id] = Album(title: title, members: [], folderId: folderId)
            if let folderId { folders[folderId]?.children.insert(id) }
            albumIds.append(id)
        }
        calls.append("create:\(titles.count):folder=\(folderId != nil)")
        return OrganizeAlbumCreation(folderId: folderId, createdFolder: createdFolder, albumIds: albumIds)
    }

    func deleteOrganizeAlbums(_ albumIds: [String]) async throws {
        if let failure = nextFailure(&deleteScript) { throw failure }
        for id in albumIds {
            if let album = albums.removeValue(forKey: id), let folderId = album.folderId {
                folders[folderId]?.children.remove(id)
            }
        }
        calls.append("delete-albums:\(albumIds.count)")
    }

    /// Like PhotoKit's check and delete in one change: a folder that still has children is kept.
    func deleteOrganizeFolderIfEmpty(_ folderId: String) async throws -> Bool {
        guard let folder = folders[folderId], folder.children.isEmpty else { return false }
        folders.removeValue(forKey: folderId)
        calls.append("delete-folder:\(folderId)")
        return true
    }

    // MARK: - Private

    private func nextFailure(_ script: inout [Error?]) -> Error? {
        guard !script.isEmpty else { return nil }
        return script.removeFirst()
    }

    private func newId(_ prefix: String) -> String {
        nextId += 1
        return "\(prefix)-\(nextId)"
    }
}

/// Counts write brackets.
actor OrganizeTestHooks: OrganizeWriteHooks {
    private(set) var begins = 0
    private(set) var ends = 0

    func beginWrite() async { begins += 1 }
    func endWrite() async { ends += 1 }
}

/// The error a scripted add throws.
struct AddFailed: Error {}

/// A journal writer that fails only the save with the given number, counting from 1.
final class NthSaveFails: @unchecked Sendable {
    private let lock = NSLock()
    private let failing: Int
    private var saves = 0

    init(failing: Int) {
        self.failing = failing
    }

    func write(_ data: Data, to url: URL) throws {
        lock.lock()
        defer { lock.unlock() }
        saves += 1
        if saves == failing { throw CocoaError(.fileWriteNoPermission) }
        try data.write(to: url, options: .atomic)
    }
}

/// Keeps what a hook saw, for assertions after the write.
actor SavedGroupProbe {
    private(set) var title: String?
    private(set) var members: Set<String> = []

    func record(title: String?, members: Set<String>) {
        self.title = title
        self.members = members
    }
}

/// A fresh, empty directory for registry and journal files.
func organizeTestDirectory() -> URL {
    FileManager.default.temporaryDirectory.appending(path: "organize-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
}

final class OrganizeServiceTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = organizeTestDirectory()
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func makeService(_ library: OrganizeTestLibrary, hooks: OrganizeTestHooks = OrganizeTestHooks(),
                             journalWriter: @escaping OrganizeFile.Writer = OrganizeFile.atomicWrite) -> OrganizeService {
        OrganizeService(library: library,
                        registry: OrganizeRegistry(directory: directory),
                        journal: OrganizeJournal(directory: directory, write: journalWriter),
                        hooks: hooks, retryDelay: .zero)
    }

    private func candidate(_ key: String, _ title: String, _ ids: [String], kind: OrganizeKind = .trip,
                           lessCertain: Bool = false) -> OrganizeCandidate {
        OrganizeCandidate(kind: kind, key: key, title: title, assetIds: ids,
                          facts: OrganizeFacts(isLessCertain: lessCertain))
    }

    private func writePlan(_ items: [OrganizeWritePlan.Item]) -> OrganizeWritePlan {
        OrganizeWritePlan(items: items, useFolder: false)
    }

    private func newAlbumItem(_ key: String, kind: OrganizeKind = .trip, _ title: String,
                              _ ids: [String]) -> OrganizeWritePlan.Item {
        OrganizeWritePlan.Item(groupKey: key, kind: kind, title: title, target: .newAlbum,
                               assetIds: ids, excludedIds: [])
    }

    private func existingAlbumItem(_ key: String, kind: OrganizeKind = .trip, albumId: String, title: String,
                                   _ ids: [String]) -> OrganizeWritePlan.Item {
        OrganizeWritePlan.Item(groupKey: key, kind: kind, title: title,
                               target: .existing(albumId: albumId, title: title),
                               assetIds: ids, excludedIds: [])
    }

    // MARK: - Titles

    func testProposalsUseRefinedTitlesOnlyForRefinableKinds() async throws {
        let library = OrganizeTestLibrary()
        await library.setAssets(Set((0..<10).map { "a\($0)" }))
        let generator = FakeAlbumTitleGenerator(respond: { _ in "Summer Escape" })
        let service = OrganizeService(library: library,
                                      registry: OrganizeRegistry(directory: directory),
                                      journal: OrganizeJournal(directory: directory),
                                      hooks: OrganizeTestHooks(), retryDelay: .zero,
                                      makeTitleSuggester: { AlbumTitleSuggester(generator: generator, language: .english) })

        let proposals = try await service.proposals(for: [
            candidate("trip.x", "Trip, June 2024", (0..<5).map { "a\($0)" }),
            candidate("category.food", "Food", (5..<10).map { "a\($0)" }, kind: .category),
        ])

        XCTAssertEqual(proposals.first { $0.candidate.key == "trip.x" }?.title, "Summer Escape")
        XCTAssertEqual(proposals.first { $0.candidate.key == "category.food" }?.title, "Food")
    }

    // MARK: - Propose, write, undo

    func testProposeWriteAndUndoRestoresTheLibrary() async throws {
        let library = OrganizeTestLibrary()
        let trip = (0..<20).map { "t\($0)" }
        let party = (0..<5).map { "p\($0)" }
        await library.setAssets(Set(trip + party))
        await library.seedAlbum("beach", title: "Beach", members: Set(trip.prefix(10)))
        let hooks = OrganizeTestHooks()
        let service = makeService(library, hooks: hooks)

        let proposals = try await service.proposals(for: [
            candidate("trip.paris", "Paris", trip),
            candidate("event.party", "Party", party, kind: .event),
        ])
        let tripProposal = try XCTUnwrap(proposals.first { $0.candidate.key == "trip.paris" })
        XCTAssertEqual(tripProposal.target, .existing(albumId: "beach", title: "Beach"))
        XCTAssertEqual(tripProposal.targetReason, .overlap)
        XCTAssertEqual(tripProposal.addCount, 10)
        XCTAssertTrue(tripProposal.isSelected)
        let partyProposal = try XCTUnwrap(proposals.first { $0.candidate.key == "event.party" })
        XCTAssertEqual(partyProposal.target, .newAlbum)
        XCTAssertEqual(partyProposal.addCount, 5)

        let plan = OrganizeWritePlan(items: [
            OrganizeWritePlan.Item(groupKey: "trip.paris", kind: .trip, title: "Paris",
                                   target: tripProposal.target, assetIds: trip, excludedIds: []),
            OrganizeWritePlan.Item(groupKey: "event.party", kind: .event, title: "Party",
                                   target: .newAlbum, assetIds: party, excludedIds: []),
        ], useFolder: true)
        let result = try await service.write(plan, progress: { _ in })

        XCTAssertEqual(result.createdAlbums, 1)
        XCTAssertEqual(result.updatedAlbums, 1)
        XCTAssertEqual(result.addedPhotos, 15)
        XCTAssertEqual(result.failedGroups, [])
        XCTAssertFalse(result.wasStopped)
        let begins = await hooks.begins
        let ends = await hooks.ends
        XCTAssertEqual(begins, 1)
        XCTAssertEqual(ends, 1)
        let beachAfterWrite = await library.albumMembers(ofAlbumTitled: "Beach")
        XCTAssertEqual(beachAfterWrite, Set(trip))

        let previewOrNil = await service.lastRunUndoPreview()
        let preview = try XCTUnwrap(previewOrNil)
        XCTAssertEqual(preview.runId, result.runId)
        XCTAssertEqual(preview.photosToRemove, 15)
        XCTAssertEqual(preview.albumsUpdated, 1)
        XCTAssertEqual(preview.albumsToDelete, 1)
        XCTAssertEqual(preview.albumsKept, 0)

        await library.resetCalls()
        let undo = try await service.undoLastRun()
        XCTAssertEqual(undo, OrganizeUndoResult(photosRemoved: 15, albumsDeleted: 1, albumsKept: 0))
        // Photos come out before any album or folder is deleted.
        let calls = await library.calls
        XCTAssertEqual(calls.map { call in String(call.prefix { $0 != ":" }) },
                       ["remove", "remove", "delete-albums", "delete-folder"])

        let beachAfterUndo = await library.albumMembers(ofAlbumTitled: "Beach")
        XCTAssertEqual(beachAfterUndo, Set(trip.prefix(10)))
        let albumTitles = await library.albumTitles
        XCTAssertEqual(albumTitles, ["Beach"])
        let folderTitles = await library.folderTitles
        XCTAssertEqual(folderTitles, [])

        let document = await OrganizeRegistry(directory: directory).document
        XCTAssertNil(document.folderId)
        XCTAssertEqual(document.createdAlbumIds, [])
        let tripGroup = try XCTUnwrap(document.groups.first { $0.key == "trip.paris" })
        XCTAssertEqual(tripGroup.albumIds, ["beach"])
        let journalRun = await OrganizeJournal(directory: directory).newestRun
        XCTAssertNil(journalRun)

        let nothingLeft = try await service.undoLastRun()
        XCTAssertEqual(nothingLeft, OrganizeUndoResult(photosRemoved: 0, albumsDeleted: 0, albumsKept: 0))
        let previewAfterUndo = await service.lastRunUndoPreview()
        XCTAssertNil(previewAfterUndo)
    }

    func testJournalFailureStopsTheWriteBeforeAnyLibraryCall() async throws {
        struct DiskFull: Error {}
        let library = OrganizeTestLibrary()
        let photos = (0..<5).map { "a\($0)" }
        await library.setAssets(Set(photos))
        let hooks = OrganizeTestHooks()
        let service = makeService(library, hooks: hooks, journalWriter: { _, _ in throw DiskFull() })
        let plan = OrganizeWritePlan(items: [
            OrganizeWritePlan.Item(groupKey: "trip.a", kind: .trip, title: "Trip", target: .newAlbum,
                                   assetIds: photos, excludedIds: []),
        ], useFolder: false)

        do {
            _ = try await service.write(plan, progress: { _ in })
            XCTFail("A failed journal save must stop the write")
        } catch {
            XCTAssertEqual(error as? OrganizeError, .journalUnavailable)
        }
        let calls = await library.calls
        XCTAssertEqual(calls, [])
        let begins = await hooks.begins
        XCTAssertEqual(begins, 0)
    }

    // MARK: - Proposals

    func testCandidateAlreadyInAnAlbumIsNotSelectedAndAnUnsureOneIsNotSelected() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<5).map { "c\($0)" }
        await library.seedAlbum("trip", title: "Trip", members: Set(photos))
        let service = makeService(library)

        let proposals = try await service.proposals(for: [
            candidate("trip.a", "Trip", photos),
            candidate("walk.b", "Walk", ["w0", "w1"], lessCertain: true),
        ])

        let complete = try XCTUnwrap(proposals.first { $0.candidate.key == "trip.a" })
        XCTAssertTrue(complete.isAlreadyComplete)
        XCTAssertFalse(complete.isSelected)
        let unsure = try XCTUnwrap(proposals.first { $0.candidate.key == "walk.b" })
        XCTAssertEqual(unsure.addCount, 2)
        XCTAssertFalse(unsure.isSelected)
    }

    func testRetargetRecountsAndRefusesAMissingAlbum() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<10).map { "r\($0)" }
        await library.seedAlbum("beach", title: "Beach", members: Set(photos.prefix(4)))
        let service = makeService(library)

        let proposals = try await service.proposals(for: [candidate("trip.a", "Trip", photos)])
        let initial = try XCTUnwrap(proposals.first)
        XCTAssertEqual(initial.target, .newAlbum)
        XCTAssertEqual(initial.addCount, 10)

        let moved = try await service.retarget(initial, to: .existing(albumId: "beach", title: "Beach"))
        XCTAssertEqual(moved.addCount, 6)
        XCTAssertEqual(moved.target, .existing(albumId: "beach", title: "Beach"))

        do {
            _ = try await service.retarget(initial, to: .existing(albumId: "gone", title: "Gone"))
            XCTFail("A missing album must be refused")
        } catch {
            XCTAssertEqual(error as? OrganizeError, .albumUnavailable)
        }
    }

    // MARK: - Dismissal

    func testDismissedGroupStaysHiddenUntilItGrowsByHalf() async throws {
        let service = makeService(OrganizeTestLibrary())
        let first = try await service.proposals(for: [candidate("trip.paris", "Paris", (0..<10).map { "d\($0)" })])
        let proposal = try XCTUnwrap(first.first)
        await service.dismiss(proposal)

        let stillHidden = try await service.proposals(for: [candidate("trip.paris", "Paris", (0..<14).map { "d\($0)" })])
        XCTAssertEqual(stillHidden, [])
        let back = try await service.proposals(for: [candidate("trip.paris", "Paris", (0..<15).map { "d\($0)" })])
        XCTAssertEqual(back.count, 1)
    }

    // MARK: - Changes made outside TidyByte

    func testUndoKeepsACreatedAlbumThatNowHoldsAUserPhoto() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<5).map { "k\($0)" }
        await library.setAssets(Set(photos + ["user"]))
        let service = makeService(library)
        _ = try await service.write(writePlan([newAlbumItem("event.party", kind: .event, "Party", photos)]),
                                    progress: { _ in })
        await library.userAdds(["user"], toAlbumTitled: "Party")

        let undo = try await service.undoLastRun()

        XCTAssertEqual(undo, OrganizeUndoResult(photosRemoved: 5, albumsDeleted: 0, albumsKept: 1))
        let titles = await library.albumTitles
        XCTAssertEqual(titles, ["Party"])
        let members = await library.albumMembers(ofAlbumTitled: "Party")
        XCTAssertEqual(members, ["user"])
    }

    func testAPhotoTheUserAddsDuringAWriteSurvivesUndo() async throws {
        let library = OrganizeTestLibrary()
        // 601 photos make two changes: 500, then 101.
        let photos = (0...600).map { "p\($0)" }
        await library.setAssets(Set(photos))
        await library.seedAlbum("beach", title: "Beach", members: [])
        // The user adds the last photo after the first change, before the second one is read.
        await library.setAddHook { attempt in
            if attempt == 1 { await library.userAdds(["p600"], toAlbumTitled: "Beach") }
        }
        let service = makeService(library)

        let result = try await service.write(
            writePlan([existingAlbumItem("trip.beach", albumId: "beach", title: "Beach", photos)]),
            progress: { _ in })
        XCTAssertEqual(result.addedPhotos, 600)

        _ = try await service.undoLastRun()
        let members = await library.albumMembers(ofAlbumTitled: "Beach")
        XCTAssertEqual(members, ["p600"])
    }

    func testUndoPreviewSettlesAnAddWhoseSaveFailed() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<3).map { "s\($0)" }
        await library.setAssets(Set(photos))
        await library.seedAlbum("beach", title: "Beach", members: [])
        // Saves: start run (1), pending add (2), settled add (3). The third fails, so the add stays pending.
        let saves = NthSaveFails(failing: 3)
        let service = makeService(library, journalWriter: { data, url in try saves.write(data, to: url) })
        _ = try await service.write(writePlan([existingAlbumItem("trip.beach", albumId: "beach", title: "Beach", photos)]),
                                    progress: { _ in })

        let previewOrNil = await service.lastRunUndoPreview()
        let preview = try XCTUnwrap(previewOrNil)
        XCTAssertEqual(preview.photosToRemove, 3)
        XCTAssertEqual(preview.albumsUpdated, 1)

        _ = try await service.undoLastRun()
        let members = await library.albumMembers(ofAlbumTitled: "Beach")
        XCTAssertEqual(members, [])
    }

    func testRetryAddsToTheAlbumTheRunAlreadyCreated() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<5).map { "n\($0)" }
        await library.setAssets(Set(photos))
        await library.setAddScript([AddFailed(), AddFailed()])
        let service = makeService(library)

        let first = try await service.write(writePlan([newAlbumItem("event.party", kind: .event, "Party", photos)]),
                                            progress: { _ in })
        XCTAssertEqual(first.failedGroups, [OrganizeFailedGroup(key: "event.party", title: "Party")])
        let albumId = try XCTUnwrap(first.createdAlbumIds["event.party"])
        let hasEventAlbums = await service.hasAlbums(kind: .event)
        XCTAssertTrue(hasEventAlbums)
        let hasTripAlbums = await service.hasAlbums(kind: .trip)
        XCTAssertFalse(hasTripAlbums)

        let retry = OrganizeWritePlan(
            items: [existingAlbumItem("event.party", kind: .event, albumId: albumId, title: "Party", photos)],
            useFolder: false, continuesRunId: first.runId)
        let second = try await service.write(retry, progress: { _ in })

        XCTAssertEqual(second.failedGroups, [])
        XCTAssertEqual(second.runId, first.runId)
        let titles = await library.albumTitles
        XCTAssertEqual(titles, ["Party"])
        let members = await library.albumMembers(ofAlbumTitled: "Party")
        XCTAssertEqual(members, Set(photos))
        let journalRunId = await OrganizeJournal(directory: directory).newestRun?.id
        XCTAssertEqual(journalRunId, first.runId)
    }

    func testWriteRefusesAnAlbumThatWasDeletedAfterReview() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<4).map { "w\($0)" }
        await library.setAssets(Set(photos))
        await library.seedAlbum("beach", title: "Beach", members: [])
        let service = makeService(library)
        await library.userDeletesAlbum(titled: "Beach")

        let result = try await service.write(
            writePlan([existingAlbumItem("trip.beach", albumId: "beach", title: "Beach", photos)]),
            progress: { _ in })

        XCTAssertEqual(result.failedGroups, [OrganizeFailedGroup(key: "trip.beach", title: "Beach")])
        XCTAssertEqual(result.addedPhotos, 0)
        let attempts = await library.addAttempts
        XCTAssertEqual(attempts, 0)
    }

    func testTwoItemsForOneAlbumAddEachPhotoOnce() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<8).map { "m\($0)" }
        await library.setAssets(Set(photos))
        await library.seedAlbum("beach", title: "Beach", members: [])
        let service = makeService(library)

        let result = try await service.write(writePlan([
            existingAlbumItem("trip.one", albumId: "beach", title: "Beach", Array(photos[0..<5])),
            existingAlbumItem("trip.two", albumId: "beach", title: "Beach", Array(photos[3..<8])),
        ]), progress: { _ in })

        let sizes = await library.addCallSizes
        XCTAssertEqual(sizes, [8])
        XCTAssertEqual(result.addedPhotos, 8)
    }

    func testTheGroupIsSavedBeforeThePhotosChange() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<3).map { "g\($0)" }
        await library.setAssets(Set(photos))
        let probe = SavedGroupProbe()
        let dir: URL = directory
        await library.setAddHook { _ in
            let group = await OrganizeRegistry(directory: dir).document.groups.first { $0.key == "event.party" }
            await probe.record(title: group?.title, members: Set(group?.memberIds ?? []))
        }
        let service = makeService(library)

        _ = try await service.write(writePlan([newAlbumItem("event.party", kind: .event, "Party", photos)]),
                                    progress: { _ in })

        let savedTitle = await probe.title
        let savedMembers = await probe.members
        XCTAssertEqual(savedTitle, "Party")
        XCTAssertEqual(savedMembers, Set(photos))
    }

    func testUndoBracketsItsLibraryChangesLikeAWrite() async throws {
        let library = OrganizeTestLibrary()
        let photos = (0..<3).map { "u\($0)" }
        await library.setAssets(Set(photos))
        let hooks = OrganizeTestHooks()
        let service = makeService(library, hooks: hooks)

        _ = try await service.write(writePlan([newAlbumItem("trip.u", "Trip", photos)]), progress: { _ in })
        _ = try await service.undoLastRun()

        let begins = await hooks.begins
        let ends = await hooks.ends
        XCTAssertEqual(begins, 2)
        XCTAssertEqual(ends, 2)
    }

    func testDismissedGroupAlsoHidesACandidateWithTheSameMembersUnderANewKey() async throws {
        let service = makeService(OrganizeTestLibrary())
        let photos = (0..<10).map { "d\($0)" }
        let first = try await service.proposals(for: [candidate("trip.paris", "Paris", photos)])
        let proposal = try XCTUnwrap(first.first)
        await service.dismiss(proposal)

        let renamed = try await service.proposals(for: [candidate("trip.paris.v2", "Paris", photos)])
        XCTAssertEqual(renamed, [])
    }

    // MARK: - Monitor suppression

    @MainActor
    func testSuppressedLibraryChangesPublishOneBumpWhenSuppressionEnds() async throws {
        let monitor = LibraryChangeMonitor()
        let before = monitor.generation
        monitor.beginSuppression()
        for _ in 0..<5 { monitor.scheduleGenerationBump() }
        try await Task.sleep(for: .milliseconds(700))
        XCTAssertEqual(monitor.generation, before)

        monitor.endSuppression()
        try await Task.sleep(for: .milliseconds(700))
        XCTAssertEqual(monitor.generation, before + 1)
    }

    @MainActor
    func testSuppressionCancelsABumpAlreadyWaitingOnTheDebounce() async throws {
        let monitor = LibraryChangeMonitor()
        let before = monitor.generation
        monitor.scheduleGenerationBump()
        monitor.beginSuppression()
        try await Task.sleep(for: .milliseconds(700))
        XCTAssertEqual(monitor.generation, before)

        monitor.endSuppression()
        try await Task.sleep(for: .milliseconds(700))
        XCTAssertEqual(monitor.generation, before + 1)
    }
}
