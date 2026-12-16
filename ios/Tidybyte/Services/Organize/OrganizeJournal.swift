import Foundation

/// One PhotoKit step of an Organize run. Each step is saved as `pending` before
/// its transaction and settled after it, so a launch after a crash can tell what
/// happened.
struct OrganizeJournalOp: Codable, Equatable, Sendable, Identifiable {
    enum Kind: Codable, Equatable, Sendable {
        /// A folder this run created. `id` is nil until the change returns.
        case folder(id: String?)
        /// An album this run created. `id` is nil until the change returns.
        case album(title: String, id: String?)
        /// Photos this run added to an album. While pending, the planned ids.
        /// Once settled, the ids that were in the album.
        case add(albumId: String, addedIds: [String])
    }

    enum Status: String, Codable, Sendable {
        case pending, done, failed
    }

    let id: UUID
    var kind: Kind
    var status: Status
}

/// The newest Organize run, with its steps.
struct OrganizeJournalRun: Codable, Equatable, Sendable {
    let id: UUID
    let startedAt: Date
    var ops: [OrganizeJournalOp]

    /// Albums this run created and settled.
    var createdAlbumIds: [String] {
        ops.compactMap { op in
            guard op.status == .done, case .album(_, let id) = op.kind else { return nil }
            return id
        }
    }

    /// The folder this run created, if it created one and settled it.
    var createdFolderId: String? {
        for op in ops where op.status == .done {
            if case .folder(let id) = op.kind, let id { return id }
        }
        return nil
    }

    /// Photos this run added, per album, from settled add steps.
    var addedByAlbum: [String: [String]] {
        var result: [String: [String]] = [:]
        for op in ops where op.status == .done {
            if case .add(let albumId, let addedIds) = op.kind {
                result[albumId, default: []] += addedIds
            }
        }
        return result
    }
}

private struct OrganizeJournalDocument: Codable {
    var version = OrganizeJournal.formatVersion
    var run: OrganizeJournalRun?
}

/// Saves each Organize run step before PhotoKit changes the library, so an
/// interrupted run can be settled and undone. Keeps only the newest run, the
/// only one Undo can reverse. File: `Application Support/Organize/journal.json`.
actor OrganizeJournal {
    static let formatVersion = 1

    private let fileURL: URL
    private let write: OrganizeFile.Writer
    private(set) var newestRun: OrganizeJournalRun?
    private(set) var isReadOnly: Bool

    init(directory: URL, write: @escaping OrganizeFile.Writer = OrganizeFile.atomicWrite) {
        fileURL = directory.appending(path: "journal.json")
        self.write = write
        switch OrganizeFile.load(OrganizeJournalDocument.self, from: fileURL, version: Self.formatVersion) {
        case .empty:
            newestRun = nil
            isReadOnly = false
        case .loaded(let document):
            newestRun = document.run
            isReadOnly = false
        case .newerVersion:
            newestRun = nil
            isReadOnly = true
        }
    }

    /// Replaces the previous run record with an empty run. Throws when the file
    /// cannot be saved. No transaction may run without a saved run.
    func startRun(id: UUID, at date: Date) throws {
        try persist(OrganizeJournalRun(id: id, startedAt: date, ops: []))
    }

    /// Saves steps as pending before their transaction. Throws when the file
    /// cannot be saved; the caller must then skip the transaction.
    func appendPending(runId: UUID, _ kinds: [OrganizeJournalOp.Kind]) throws -> [UUID] {
        guard var run = newestRun, run.id == runId else { throw OrganizeStoreError.noRun }
        let ops = kinds.map { OrganizeJournalOp(id: UUID(), kind: $0, status: .pending) }
        run.ops += ops
        try persist(run)
        return ops.map(\.id)
    }

    /// Settles steps after their transaction. `kinds` sets the ids a step learned
    /// from its change. The record changes only when the save succeeds.
    func settle(_ opIds: [UUID], as status: OrganizeJournalOp.Status, kinds: [UUID: OrganizeJournalOp.Kind] = [:]) throws {
        guard var run = newestRun else { return }
        for index in run.ops.indices where opIds.contains(run.ops[index].id) {
            run.ops[index].status = status
            if let kind = kinds[run.ops[index].id] { run.ops[index].kind = kind }
        }
        try persist(run)
    }

    /// Forgets the run after Undo, so it cannot be undone twice.
    func removeRun() throws {
        try persist(nil)
    }

    /// Settles pending steps left by an earlier launch. A pending add counts the
    /// planned photos that are now in the album. A pending album or folder with no
    /// id cannot be matched to the library, so it is marked failed and left alone.
    func reconcile(against library: OrganizeLibraryReading) async {
        guard let run = newestRun, run.ops.contains(where: { $0.status == .pending }) else { return }
        // Read first, then apply in one actor turn, so no concurrent change is lost.
        var settled: [(id: UUID, status: OrganizeJournalOp.Status, kind: OrganizeJournalOp.Kind)] = []
        for op in run.ops where op.status == .pending {
            switch op.kind {
            case .folder(let id):
                let exists = await folderExists(id, library)
                settled.append((op.id, exists ? .done : .failed, op.kind))
            case .album(let title, let id):
                let exists = await albumExists(id, library)
                settled.append((op.id, exists ? .done : .failed, .album(title: title, id: id)))
            case .add(let albumId, let planned):
                let members = await library.organizeMemberIds(albumId: albumId) ?? []
                let added = planned.filter { members.contains($0) }
                settled.append((op.id, added.isEmpty ? .failed : .done, .add(albumId: albumId, addedIds: added)))
            }
        }
        guard var current = newestRun, current.id == run.id else { return }
        for result in settled {
            guard let index = current.ops.firstIndex(where: { $0.id == result.id }) else { continue }
            current.ops[index].status = result.status
            current.ops[index].kind = result.kind
        }
        do {
            try persist(current)
        } catch {
            AppLog.app.error("Organize could not save reconciled journal steps")
        }
    }

    // MARK: - Private

    private func folderExists(_ id: String?, _ library: OrganizeLibraryReading) async -> Bool {
        guard let id else { return false }
        return await library.organizeChildIds(folderId: id) != nil
    }

    // shortcut: a pending album with no id is failed, never adopted by title. A crash between create and settle
    // can leave an untracked album. Upgrade to a title lookup if device tests show orphaned albums.
    private func albumExists(_ id: String?, _ library: OrganizeLibraryReading) async -> Bool {
        guard let id else { return false }
        return await library.organizeMemberIds(albumId: id) != nil
    }

    private func persist(_ run: OrganizeJournalRun?) throws {
        guard !isReadOnly else { throw OrganizeStoreError.readOnly }
        let data = try JSONEncoder().encode(OrganizeJournalDocument(run: run))
        try FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try write(data, fileURL)
        newestRun = run
    }
}

/// Works out what Undo does to the newest run. Pure: the caller reads the library
/// and passes in the current state.
enum OrganizeUndoPlanner {
    struct Removal: Equatable, Sendable {
        let albumId: String
        let assetIds: [String]
    }

    struct Plan: Equatable, Sendable {
        /// Recorded photos to take out of albums that still exist, by album id.
        /// Applied before any delete.
        var removals: [Removal]
        /// Created albums that are empty once the removals are done.
        var albumsToDelete: [String]
        /// Created albums that still hold photos the user added. They stay.
        var albumsKept: [String]
        /// The run's folder. Set only when the run created it and it is empty once
        /// the album deletes are done. Folder delete is recursive, so this guard is
        /// the only protection against removing photos' albums.
        var folderToDelete: String?
        /// Unique photos removed from albums.
        var photosToRemove: Int
        /// Existing albums that the run did not create and that lose photos.
        var albumsUpdated: Int
    }

    /// - Parameters:
    ///   - albumMembers: Members of each album that still exists. A missing key means gone.
    ///   - folderChildIds: Children of the run's folder, or nil when the folder is gone.
    static func plan(run: OrganizeJournalRun, albumMembers: [String: Set<String>], folderChildIds: Set<String>?) -> Plan {
        let added = run.addedByAlbum
        var removals: [Removal] = []
        var removedAll = Set<String>()
        for (albumId, ids) in added.sorted(by: { $0.key < $1.key }) {
            guard let members = albumMembers[albumId] else { continue }
            let removed = ids.filter { members.contains($0) }
            guard !removed.isEmpty else { continue }
            removals.append(Removal(albumId: albumId, assetIds: removed))
            removedAll.formUnion(removed)
        }

        var toDelete: [String] = []
        var kept: [String] = []
        for albumId in run.createdAlbumIds {
            guard let members = albumMembers[albumId] else { continue }
            if members.subtracting(added[albumId] ?? []).isEmpty {
                toDelete.append(albumId)
            } else {
                kept.append(albumId)
            }
        }

        var folder: String?
        if let folderId = run.createdFolderId, let children = folderChildIds,
           children.subtracting(toDelete).isEmpty {
            folder = folderId
        }

        let created = Set(run.createdAlbumIds)
        return Plan(
            removals: removals,
            albumsToDelete: toDelete,
            albumsKept: kept,
            folderToDelete: folder,
            photosToRemove: removedAll.count,
            albumsUpdated: removals.filter { !created.contains($0.albumId) }.count
        )
    }
}
