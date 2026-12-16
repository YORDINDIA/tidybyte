import Foundation

/// An album that accepts photos, with its members. Built by the PhotoKit layer.
struct OrganizeTargetAlbum: Sendable, Equatable {
    let id: String
    let title: String
    let memberIds: Set<String>
}

/// Result of one create change. `albumIds` follow the order of the titles asked for.
struct OrganizeAlbumCreation: Sendable, Equatable {
    let folderId: String?
    let createdFolder: Bool
    let albumIds: [String]
}

/// Read-only library state. The journal and Undo use it.
protocol OrganizeLibraryReading: Sendable {
    /// Member ids of an album, hidden photos included, or nil when the album no longer exists.
    func organizeMemberIds(albumId: String) async -> Set<String>?
    /// Child ids of a folder, or nil when the folder no longer exists.
    func organizeChildIds(folderId: String) async -> Set<String>?
}

/// The PhotoKit operations Organize needs. Tests use a fake. `PhotoLibraryService` conforms.
protocol OrganizePhotoKit: OrganizeLibraryReading {
    func organizeTargetAlbums() async -> [OrganizeTargetAlbum]
    /// Titles of every user album, shared ones included, for collision checks.
    func organizeAlbumTitles() async -> [String]
    func existingIds(_ ids: [String]) async -> Set<String>
    func addToAlbum(assetIdentifiers: [String], albumIdentifier: String) async throws
    func removeFromAlbum(assetIdentifiers: [String], albumIdentifier: String) async throws
    /// The folder to reuse: `id` when it still exists, else a top-level folder titled `title`.
    func organizeFindFolder(id: String?, title: String) async -> String?
    func createOrganizeAlbums(titles: [String], folderTitle: String?, existingFolderId: String?) async throws -> OrganizeAlbumCreation
    func deleteOrganizeAlbums(_ albumIds: [String]) async throws
    /// Deletes the folder only when it has no children. The check and the delete are one change.
    /// Returns true when the folder was deleted.
    func deleteOrganizeFolderIfEmpty(_ folderId: String) async throws -> Bool
}

/// Brackets a write run. The library monitor ignores changes between the two
/// calls and publishes one change at the end.
protocol OrganizeWriteHooks: Sendable {
    func beginWrite() async
    func endWrite() async
}

extension PhotoLibraryService: OrganizePhotoKit {}

/// Writes one Organize run: the folder and new albums in one change, then photos
/// in chunks of 500. Each change is journaled as pending first and settled after.
/// One instance serves one write, so a stop request from an earlier write never carries over.
actor AlbumWriteService {
    /// shortcut: one change per 500 photos keeps progress and retry granular.
    /// Upgrade only if on-device timing shows the per-change cost dominates.
    static let chunkSize = 500
    /// Failed changes in a row, after the retry, that stop the run.
    static let consecutiveFailureLimit = 3
    /// Brand name, not translated.
    static let folderTitle = "TidyByte"

    enum StopReason: Equatable, Sendable {
        /// The user declined a system prompt.
        case declined
        /// `requestStop()` was called. The run stopped after the current change.
        case requested
        case consecutiveFailures
        /// A pending step could not be saved, so its change did not run.
        case journalUnavailable
        case cancelled
    }

    /// An album the run wrote to, for the registry.
    struct Linked: Equatable, Sendable {
        let groupKey: String
        let albumId: String
        let created: Bool
    }

    struct Outcome: Equatable, Sendable {
        var createdAlbums = 0
        var updatedAlbums = 0
        var addedPhotos = 0
        var failedGroups: [OrganizeFailedGroup] = []
        var skippedMissing = 0
        /// nil when the run reached the end of the plan.
        var stopReason: StopReason?
        var folderId: String?
        var createdFolder = false
        var linked: [Linked] = []
        var createdAlbumIdsByKey: [String: String] = [:]
        var updatedAlbumIds: Set<String> = []
    }

    private struct Work {
        let item: OrganizeWritePlan.Item
        var albumId: String?
        let created: Bool
        /// Photos to add: in the plan, present in the library, and not yet in the target.
        var planned: [String]
    }

    private let library: OrganizePhotoKit
    private let journal: OrganizeJournal
    private let hooks: OrganizeWriteHooks
    private let retryDelay: Duration
    private var stopRequested = false
    private var consecutiveFailures = 0

    init(library: OrganizePhotoKit, journal: OrganizeJournal, hooks: OrganizeWriteHooks, retryDelay: Duration) {
        self.library = library
        self.journal = journal
        self.hooks = hooks
        self.retryDelay = retryDelay
    }

    /// Stops after the change in progress. Nothing is undone.
    func requestStop() {
        stopRequested = true
    }

    var isStopRequested: Bool { stopRequested }

    /// Splits `items` into runs of at most `size`, in order.
    static func chunks<Element>(_ items: [Element], size: Int) -> [[Element]] {
        stride(from: 0, to: items.count, by: size).map { start in
            Array(items[start..<min(start + size, items.count)])
        }
    }

    /// Runs the plan. Never throws: a stop is reported in the outcome.
    func run(runId: UUID, plan: OrganizeWritePlan, folderId: String?,
             progress: @escaping @Sendable (OrganizeWriteProgress) -> Void) async -> Outcome {
        consecutiveFailures = 0
        await hooks.beginWrite()
        let outcome = await execute(runId: runId, plan: plan, folderId: folderId, progress: progress)
        await hooks.endWrite()
        return outcome
    }

    // MARK: - Steps

    private func execute(runId: UUID, plan: OrganizeWritePlan, folderId: String?,
                         progress: @escaping @Sendable (OrganizeWriteProgress) -> Void) async -> Outcome {
        var outcome = Outcome()
        if stopRequested {
            outcome.stopReason = .requested
            return outcome
        }
        let requested = Set(plan.items.flatMap(\.assetIds))
        let present = await library.existingIds(Array(requested))
        outcome.skippedMissing = requested.subtracting(present).count

        var works = await plannedWork(for: plan, present: present, outcome: &outcome)
        if works.contains(where: { $0.created }) {
            // A stop requested during startup must not create anything.
            if stopRequested {
                outcome.stopReason = .requested
                return outcome
            }
            guard await createNewAlbums(runId: runId, plan: plan, folderId: folderId, works: &works, outcome: &outcome) else {
                return outcome
            }
        }
        await addPhotos(runId: runId, works: works, progress: progress, outcome: &outcome)
        return outcome
    }

    /// Reads each target now, not at review time. A target that is no longer
    /// eligible, or no longer exists, is failed. Two items that name one album
    /// share one work, so each photo is added once.
    private func plannedWork(for plan: OrganizeWritePlan, present: Set<String>, outcome: inout Outcome) async -> [Work] {
        let eligible = Set(await library.organizeTargetAlbums().map(\.id))
        var works: [Work] = []
        var workIndexByAlbum: [String: Int] = [:]
        for item in plan.items {
            let excluded = Set(item.excludedIds)
            var seen = Set<String>()
            let ids = item.assetIds.filter { present.contains($0) && !excluded.contains($0) && seen.insert($0).inserted }
            switch item.target {
            case .existing(let albumId, _):
                guard eligible.contains(albumId), let members = await library.organizeMemberIds(albumId: albumId) else {
                    outcome.failedGroups.append(OrganizeFailedGroup(key: item.groupKey, title: item.title))
                    continue
                }
                outcome.linked.append(Linked(groupKey: item.groupKey, albumId: albumId, created: false))
                let planned = ids.filter { !members.contains($0) }
                if let index = workIndexByAlbum[albumId] {
                    let known = Set(works[index].planned)
                    works[index].planned += planned.filter { !known.contains($0) }
                } else if !planned.isEmpty {
                    workIndexByAlbum[albumId] = works.count
                    works.append(Work(item: item, albumId: albumId, created: false, planned: planned))
                }
            case .newAlbum:
                if !ids.isEmpty {
                    works.append(Work(item: item, albumId: nil, created: true, planned: ids))
                }
            }
        }
        return works
    }

    /// Creates the folder (if needed) and every new album in one change. Returns
    /// false when the run must stop.
    private func createNewAlbums(runId: UUID, plan: OrganizeWritePlan, folderId: String?,
                                 works: inout [Work], outcome: inout Outcome) async -> Bool {
        let newIndices = works.indices.filter { works[$0].created }
        let titles = newIndices.map { works[$0].item.title }
        let folderTitle: String? = plan.useFolder ? Self.folderTitle : nil
        let existingFolder = folderTitle == nil
            ? nil
            : await library.organizeFindFolder(id: folderId, title: Self.folderTitle)
        let needsFolder = folderTitle != nil && existingFolder == nil

        let kinds: [OrganizeJournalOp.Kind] = (needsFolder ? [.folder(id: nil)] : []) + titles.map { .album(title: $0, id: nil) }
        let opIds: [UUID]
        do {
            opIds = try await journal.appendPending(runId: runId, kinds)
        } catch {
            outcome.stopReason = .journalUnavailable
            return false
        }
        let folderOp = needsFolder ? opIds.first : nil
        let albumOps = Array(opIds.dropFirst(needsFolder ? 1 : 0))

        let library = self.library
        do {
            let creation = try await attempt {
                try await library.createOrganizeAlbums(titles: titles, folderTitle: folderTitle, existingFolderId: existingFolder)
            }
            guard creation.albumIds.count == titles.count else { throw PhotoServiceError.albumCreationFailed }
            var settledKinds: [UUID: OrganizeJournalOp.Kind] = [:]
            if let folderOp, let id = creation.folderId { settledKinds[folderOp] = .folder(id: id) }
            for (offset, opId) in albumOps.enumerated() {
                settledKinds[opId] = .album(title: titles[offset], id: creation.albumIds[offset])
            }
            await settle(opIds, .done, kinds: settledKinds)
            outcome.folderId = creation.folderId
            outcome.createdFolder = creation.createdFolder
            for (offset, index) in newIndices.enumerated() {
                let albumId = creation.albumIds[offset]
                works[index].albumId = albumId
                outcome.createdAlbums += 1
                outcome.createdAlbumIdsByKey[works[index].item.groupKey] = albumId
                outcome.linked.append(Linked(groupKey: works[index].item.groupKey, albumId: albumId, created: true))
            }
            consecutiveFailures = 0
            return true
        } catch {
            await settle(opIds, .failed)
            if error is CancellationError {
                outcome.stopReason = .cancelled
                return false
            }
            if PhotoServiceError.isUserDeclined(error) {
                outcome.stopReason = .declined
                return false
            }
            outcome.failedGroups += newIndices.map { OrganizeFailedGroup(key: works[$0].item.groupKey, title: works[$0].item.title) }
            consecutiveFailures += 1
            if consecutiveFailures >= Self.consecutiveFailureLimit {
                outcome.stopReason = .consecutiveFailures
                return false
            }
            return true
        }
    }

    private func addPhotos(runId: UUID, works: [Work],
                           progress: @escaping @Sendable (OrganizeWriteProgress) -> Void,
                           outcome: inout Outcome) async {
        let active = works.filter { $0.albumId != nil }
        let library = self.library
        for (position, work) in active.enumerated() {
            guard let albumId = work.albumId else { continue }
            var added = 0
            var failed = false
            var stop: StopReason?
            for chunk in Self.chunks(work.planned, size: Self.chunkSize) {
                if stopRequested { stop = .requested; break }
                if Task.isCancelled { stop = .cancelled; break }
                // Read the album now. A photo it already holds is neither added nor
                // journaled, so Undo can never remove a photo the user had before.
                guard let members = await library.organizeMemberIds(albumId: albumId) else {
                    failed = true
                    consecutiveFailures += 1
                    break
                }
                let toAdd = chunk.filter { !members.contains($0) }
                guard !toAdd.isEmpty else {
                    progress(OrganizeWriteProgress(albumTitle: work.item.title, albumIndex: position + 1,
                                                   albumCount: active.count, addedInAlbum: added,
                                                   totalInAlbum: work.planned.count))
                    continue
                }
                let opIds: [UUID]
                do {
                    opIds = try await journal.appendPending(runId: runId, [.add(albumId: albumId, addedIds: toAdd)])
                } catch {
                    stop = .journalUnavailable
                    break
                }
                do {
                    try await attempt {
                        try await library.addToAlbum(assetIdentifiers: toAdd, albumIdentifier: albumId)
                    }
                    await settle(opIds, .done)
                    added += toAdd.count
                    consecutiveFailures = 0
                    progress(OrganizeWriteProgress(albumTitle: work.item.title, albumIndex: position + 1,
                                                   albumCount: active.count, addedInAlbum: added,
                                                   totalInAlbum: work.planned.count))
                } catch {
                    await settle(opIds, .failed)
                    if error is CancellationError { stop = .cancelled; break }
                    if PhotoServiceError.isUserDeclined(error) { stop = .declined; break }
                    failed = true
                    consecutiveFailures += 1
                    break
                }
            }
            if !work.created, added > 0 {
                outcome.updatedAlbums += 1
                outcome.updatedAlbumIds.insert(albumId)
            }
            outcome.addedPhotos += added
            if failed { outcome.failedGroups.append(OrganizeFailedGroup(key: work.item.groupKey, title: work.item.title)) }
            if let stop {
                outcome.stopReason = stop
                return
            }
            if consecutiveFailures >= Self.consecutiveFailureLimit {
                outcome.stopReason = .consecutiveFailures
                return
            }
        }
    }

    // MARK: - Helpers

    /// Runs `operation`. A failure other than a decline or a cancel is retried once after `retryDelay`.
    private func attempt<T: Sendable>(_ operation: @escaping @Sendable () async throws -> T) async throws -> T {
        do {
            return try await operation()
        } catch {
            if error is CancellationError || PhotoServiceError.isUserDeclined(error) { throw error }
            try await Task.sleep(for: retryDelay)
            return try await operation()
        }
    }

    /// A settle that fails is logged. The pending step stays, and reconciliation settles it on the next launch.
    private func settle(_ opIds: [UUID], _ status: OrganizeJournalOp.Status,
                        kinds: [UUID: OrganizeJournalOp.Kind] = [:]) async {
        do {
            try await journal.settle(opIds, as: status, kinds: kinds)
        } catch {
            AppLog.app.error("Organize could not settle a journal step")
        }
    }
}
