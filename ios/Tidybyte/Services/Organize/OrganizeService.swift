import Foundation

/// Errors the Organize screens show.
enum OrganizeError: LocalizedError, Sendable {
    case busy
    case journalUnavailable
    case albumUnavailable
    case undoFailed

    var errorDescription: String? {
        switch self {
        case .busy: L10n.string("Organize is already writing albums.")
        case .journalUnavailable: L10n.string("Organize could not save its progress file. No albums were changed.")
        case .albumUnavailable: L10n.string("That album is no longer in your library.")
        case .undoFailed: L10n.string("Organize could not undo the last run. Try again.")
        }
    }
}

/// Suppresses library-change bumps through `LibraryChangeMonitor.current`. A no-op before the monitor starts.
struct LibraryMonitorWriteHooks: OrganizeWriteHooks {
    func beginWrite() async {
        await MainActor.run { LibraryChangeMonitor.current?.beginSuppression() }
    }

    func endWrite() async {
        await MainActor.run { LibraryChangeMonitor.current?.endSuppression() }
    }
}

/// Matches candidates to albums, writes runs, and undoes the newest run. The UI
/// talks to it only through `OrganizeServicing`.
actor OrganizeService: OrganizeServicing {
    private let library: OrganizePhotoKit
    private let registry: OrganizeRegistry
    private let journal: OrganizeJournal
    private let hooks: OrganizeWriteHooks
    private let retryDelay: Duration
    /// The writer of the current write. Replaced at the start of each write.
    private var writer: AlbumWriteService
    /// The title the engine proposed for each group key, before any user edit.
    private var suggestedTitles: [String: String] = [:]
    private var isWriting = false
    private var reconcileTask: Task<Void, Never>?
    /// Builds the title refiner per call, so an in-app language change takes effect. Nil keeps engine titles.
    private let makeTitleSuggester: (@Sendable () -> AlbumTitleSuggester)?

    init(library: OrganizePhotoKit, registry: OrganizeRegistry, journal: OrganizeJournal,
         hooks: OrganizeWriteHooks = LibraryMonitorWriteHooks(), retryDelay: Duration = .seconds(2),
         makeTitleSuggester: (@Sendable () -> AlbumTitleSuggester)? = nil) {
        self.library = library
        self.makeTitleSuggester = makeTitleSuggester
        self.registry = registry
        self.journal = journal
        self.hooks = hooks
        self.retryDelay = retryDelay
        writer = AlbumWriteService(library: library, journal: journal, hooks: hooks, retryDelay: retryDelay)
    }

    /// The app's instance: files in `Application Support/Organize`, the shared photo library.
    static func live() -> OrganizeService {
        let directory = URL.applicationSupportDirectory.appending(path: "Organize", directoryHint: .isDirectory)
        return OrganizeService(library: PhotoLibraryService.shared,
                               registry: OrganizeRegistry(directory: directory),
                               journal: OrganizeJournal(directory: directory),
                               makeTitleSuggester: { AlbumTitleSuggester.live() })
    }

    // MARK: - OrganizeServicing

    func proposals(for candidates: [OrganizeCandidate]) async throws -> [OrganizeProposal] {
        await ensureReconciled()
        let groups = await registry.document.groups
        let links = groups.map(Self.link)
        let targets = await library.organizeTargetAlbums()
        let takenTitles = await library.organizeAlbumTitles()
        let albums = targets.map { AlbumTargetMatcher.Album(id: $0.id, title: $0.title, members: $0.memberIds) }
        let membersById = Dictionary(targets.map { ($0.id, $0.memberIds) }, uniquingKeysWith: { first, _ in first })

        // A dismissed group hides the candidate that is the same group: same key, or Jaccard ≥ 0.5.
        var open = candidates.filter { candidate in
            let probe = AlbumTargetMatcher.Candidate(key: candidate.key, kind: candidate.kind,
                                                     title: candidate.title, members: Set(candidate.assetIds))
            return !groups.indices.contains { index in
                OrganizeRegistry.staysDismissed(groups[index], currentCount: candidate.assetIds.count)
                    && AlbumTargetMatcher.isLinked(probe, links[index])
            }
        }
        if let makeTitleSuggester {
            let editable = open.filter { candidate in
                !groups.contains { $0.key == candidate.key && $0.kind == candidate.kind && $0.titleIsUserEdited }
            }
            let refined = await makeTitleSuggester().suggest(for: editable, existingTitles: takenTitles)
            let byKey = Dictionary(refined.map { ($0.key, $0) }, uniquingKeysWith: { first, _ in first })
            open = open.map { byKey[$0.key] ?? $0 }
        }
        let matcherCandidates = open.map {
            AlbumTargetMatcher.Candidate(key: $0.key, kind: $0.kind, title: $0.title, members: Set($0.assetIds))
        }
        let decisions = AlbumTargetMatcher.decide(candidates: matcherCandidates, albums: albums,
                                                  links: links, takenTitles: takenTitles)

        var proposals: [OrganizeProposal] = []
        for (index, candidate) in open.enumerated() {
            let matcherCandidate = matcherCandidates[index]
            let decision = decisions[index]
            let excluded = Set(zip(groups, links)
                .filter { AlbumTargetMatcher.isLinked(matcherCandidate, $0.1) }
                .flatMap { $0.0.excludedIds })
                .intersection(matcherCandidate.members)
            let title: String
            if let own = groups.first(where: { $0.key == candidate.key && $0.kind == candidate.kind }), own.titleIsUserEdited {
                title = own.title
            } else {
                title = decision.newTitle ?? candidate.title
            }
            suggestedTitles[candidate.key] = decision.newTitle ?? candidate.title

            var targetMembers: Set<String> = []
            if case .existing(let albumId, _) = decision.target {
                targetMembers = membersById[albumId] ?? []
            }
            let addCount = AlbumTargetMatcher.addCount(members: matcherCandidate.members, excluded: excluded,
                                                       targetMembers: targetMembers)
            proposals.append(OrganizeProposal(
                candidate: candidate,
                title: title,
                isSelected: !candidate.facts.isLessCertain && addCount > 0,
                target: decision.target,
                targetReason: decision.reason,
                alternatives: decision.alternatives,
                excludedIds: excluded,
                addCount: addCount
            ))
        }
        return proposals
    }

    func eligibleTargets() async throws -> [AlbumTargetInfo] {
        await library.organizeTargetAlbums().map { AlbumTargetInfo(id: $0.id, title: $0.title, count: $0.memberIds.count) }
    }

    func retarget(_ proposal: OrganizeProposal, to target: AlbumTarget) async throws -> OrganizeProposal {
        let members = Set(proposal.candidate.assetIds)
        var next = proposal
        next.target = target
        var targetMembers: Set<String> = []
        switch target {
        case .newAlbum:
            next.targetReason = nil
        case .existing(let albumId, let title):
            guard let current = await library.organizeMemberIds(albumId: albumId) else {
                throw OrganizeError.albumUnavailable
            }
            targetMembers = current
            next.targetReason = AlbumTargetMatcher.reason(
                candidateTitle: proposal.candidate.title, members: members,
                album: AlbumTargetMatcher.Album(id: albumId, title: title, members: current))
        }
        next.addCount = AlbumTargetMatcher.addCount(members: members, excluded: proposal.excludedIds,
                                                    targetMembers: targetMembers)
        if next.addCount == 0 { next.isSelected = false }
        return next
    }

    func dismiss(_ proposal: OrganizeProposal) async {
        let candidate = proposal.candidate
        let members = candidate.assetIds
        let excluded = proposal.excludedIds
        let edited = proposal.title != (suggestedTitles[candidate.key] ?? candidate.title)
        do {
            try await registry.update { document in
                Self.upsert(&document, kind: candidate.kind, key: candidate.key, title: proposal.title) { group in
                    group.title = proposal.title
                    group.titleIsUserEdited = edited
                    group.memberIds = members.sorted()
                    group.excludedIds = Array(Set(group.excludedIds).union(excluded)).sorted()
                    group.dismissedAtCount = members.count
                }
            }
        } catch {
            AppLog.app.error("Organize could not save a dismissed group")
        }
    }

    func hasAlbums(kind: OrganizeKind) async -> Bool {
        let document = await registry.document
        return document.groups.contains { group in
            group.kind == kind && group.albumIds.contains { document.createdAlbumIds.contains($0) }
        }
    }

    func write(_ plan: OrganizeWritePlan,
               progress: @escaping @Sendable (OrganizeWriteProgress) -> Void) async throws -> OrganizeRunResult {
        guard !isWriting else { throw OrganizeError.busy }
        isWriting = true
        defer { isWriting = false }
        // A new writer for each write. Its stop flag starts clear, and a stop
        // requested from here on, even while the run starts, reaches it.
        writer = AlbumWriteService(library: library, journal: journal, hooks: hooks, retryDelay: retryDelay)
        let current = writer
        await ensureReconciled()
        if await current.isStopRequested {
            return OrganizeRunResult(runId: UUID(), createdAlbums: 0, updatedAlbums: 0, addedPhotos: 0,
                                     failedGroups: [], skippedMissing: 0, wasStopped: true)
        }

        // No transaction runs unless its run is saved in the journal.
        let runId: UUID
        if let continued = plan.continuesRunId, await journal.newestRun?.id == continued {
            runId = continued
        } else {
            runId = UUID()
            do {
                try await journal.startRun(id: runId, at: Date())
            } catch {
                throw OrganizeError.journalUnavailable
            }
        }
        // Saved before PhotoKit changes anything, so a kill mid-write keeps the user's edits.
        await saveRegistry(plan, outcome: nil)
        let folderId = await registry.document.folderId
        let outcome = await current.run(runId: runId, plan: plan, folderId: folderId, progress: progress)
        await saveRegistry(plan, outcome: outcome)
        return OrganizeRunResult(
            runId: runId,
            createdAlbums: outcome.createdAlbums,
            updatedAlbums: outcome.updatedAlbums,
            addedPhotos: outcome.addedPhotos,
            failedGroups: outcome.failedGroups,
            skippedMissing: outcome.skippedMissing,
            wasStopped: outcome.stopReason != nil,
            wasDeclined: outcome.stopReason == .declined,
            createdAlbumIds: outcome.createdAlbumIdsByKey,
            updatedAlbumIds: outcome.updatedAlbumIds
        )
    }

    func requestStop() async {
        await writer.requestStop()
    }

    func lastRunUndoPreview() async -> OrganizeUndoPreview? {
        // A write in progress owns its pending steps. Settle them only between writes.
        if !isWriting { await journal.reconcile(against: library) }
        guard let run = await journal.newestRun else { return nil }
        let plan = await undoPlan(for: run)
        guard plan.photosToRemove > 0 || !plan.albumsToDelete.isEmpty || plan.folderToDelete != nil else { return nil }
        return OrganizeUndoPreview(runId: run.id,
                                   photosToRemove: plan.photosToRemove,
                                   albumsUpdated: plan.albumsUpdated,
                                   albumsToDelete: plan.albumsToDelete.count,
                                   albumsKept: plan.albumsKept.count)
    }

    func undoLastRun() async throws -> OrganizeUndoResult {
        guard !isWriting else { throw OrganizeError.busy }
        isWriting = true
        defer { isWriting = false }
        return try await bracketed {
            try await performUndo()
        }
    }

    // MARK: - Private

    /// Settles pending journal steps once per launch, before the first use.
    private func ensureReconciled() async {
        if reconcileTask == nil {
            let journal = self.journal
            let library = self.library
            reconcileTask = Task { await journal.reconcile(against: library) }
        }
        await reconcileTask?.value
    }

    private func performUndo() async throws -> OrganizeUndoResult {
        // Settle steps that a failed save left pending. A pending add that did
        // reach the library is then reversed too.
        await journal.reconcile(against: library)
        guard let run = await journal.newestRun else {
            return OrganizeUndoResult(photosRemoved: 0, albumsDeleted: 0, albumsKept: 0)
        }
        let plan = await undoPlan(for: run)
        let addedByAlbum = run.addedByAlbum
        var deletable: [String] = []
        var gone = 0
        var folderDeleted = false
        do {
            // Order: remove recorded photos, delete empty created albums, then the folder.
            for removal in plan.removals {
                // An album deleted since the preview has nothing left to remove.
                guard await library.organizeMemberIds(albumId: removal.albumId) != nil else { continue }
                for chunk in AlbumWriteService.chunks(removal.assetIds, size: AlbumWriteService.chunkSize) {
                    try await library.removeFromAlbum(assetIdentifiers: chunk, albumIdentifier: removal.albumId)
                }
            }
            // The plan is a snapshot. Read each album again. An album that holds a
            // photo this run did not add stays, and so does its folder.
            for albumId in plan.albumsToDelete {
                guard let members = await library.organizeMemberIds(albumId: albumId) else {
                    gone += 1
                    continue
                }
                if members.isSubset(of: Set(addedByAlbum[albumId] ?? [])) {
                    deletable.append(albumId)
                }
            }
            if !deletable.isEmpty {
                try await library.deleteOrganizeAlbums(deletable)
            }
            if let folderId = plan.folderToDelete {
                folderDeleted = try await library.deleteOrganizeFolderIfEmpty(folderId)
            }
        } catch {
            throw OrganizeError.undoFailed
        }

        do {
            try await journal.removeRun()
        } catch {
            AppLog.app.error("Organize could not clear the undone run from its journal")
        }
        let deleted = Set(deletable)
        let folder = folderDeleted ? plan.folderToDelete : nil
        try? await registry.update { document in
            document.createdAlbumIds.removeAll { deleted.contains($0) }
            if let folder, document.folderId == folder { document.folderId = nil }
            for index in document.groups.indices {
                document.groups[index].albumIds.removeAll { deleted.contains($0) }
            }
        }
        let keptNow = plan.albumsToDelete.count - deletable.count - gone
        return OrganizeUndoResult(photosRemoved: plan.photosToRemove,
                                  albumsDeleted: deletable.count,
                                  albumsKept: plan.albumsKept.count + keptNow)
    }

    private func undoPlan(for run: OrganizeJournalRun) async -> OrganizeUndoPlanner.Plan {
        var albumMembers: [String: Set<String>] = [:]
        for albumId in Set(run.createdAlbumIds).union(run.addedByAlbum.keys) {
            if let members = await library.organizeMemberIds(albumId: albumId) {
                albumMembers[albumId] = members
            }
        }
        var folderChildren: Set<String>?
        if let folderId = run.createdFolderId {
            folderChildren = await library.organizeChildIds(folderId: folderId)
        }
        return OrganizeUndoPlanner.plan(run: run, albumMembers: albumMembers, folderChildIds: folderChildren)
    }

    /// Runs `work` with the write suppression on, and always ends it.
    private func bracketed<T>(_ work: () async throws -> T) async throws -> T {
        await hooks.beginWrite()
        do {
            let value = try await work()
            await hooks.endWrite()
            return value
        } catch {
            await hooks.endWrite()
            throw error
        }
    }

    /// Saves the groups of a plan, and, after a write, the albums and folder it made.
    /// A save failure is logged: the albums already exist, so the run still reports its result.
    private func saveRegistry(_ plan: OrganizeWritePlan, outcome: AlbumWriteService.Outcome?) async {
        let now = Date()
        let suggested = suggestedTitles
        do {
            try await registry.update { document in
                for item in plan.items {
                    Self.upsert(&document, kind: item.kind, key: item.groupKey, title: item.title) { group in
                        group.title = item.title
                        group.titleIsUserEdited = item.title != (suggested[item.groupKey] ?? item.title)
                        group.memberIds = Array(Set(item.assetIds + item.excludedIds)).sorted()
                        group.excludedIds = Array(Set(group.excludedIds).union(item.excludedIds)).sorted()
                        group.dismissedAtCount = nil
                        group.lastSeen = now
                        for link in outcome?.linked ?? [] where link.groupKey == item.groupKey && !group.albumIds.contains(link.albumId) {
                            group.albumIds.append(link.albumId)
                        }
                    }
                }
                for link in outcome?.linked ?? [] where link.created && !document.createdAlbumIds.contains(link.albumId) {
                    document.createdAlbumIds.append(link.albumId)
                }
                if let folderId = outcome?.folderId {
                    document.folderId = folderId
                }
            }
        } catch {
            AppLog.app.error("Organize could not save the registry")
        }
    }

    /// Finds or creates the group for `key` and `kind`, then applies `change`.
    private static func upsert(_ document: inout OrganizeRegistryDocument, kind: OrganizeKind, key: String,
                               title: String, _ change: (inout OrganizeGroup) -> Void) {
        if let index = document.groups.firstIndex(where: { $0.key == key && $0.kind == kind }) {
            change(&document.groups[index])
        } else {
            var group = OrganizeGroup(id: UUID(), kind: kind, key: key, title: title, titleIsUserEdited: false,
                                      memberIds: [], excludedIds: [], albumIds: [], dismissedAtCount: nil,
                                      lastSeen: Date())
            change(&group)
            document.groups.append(group)
        }
    }

    private static func link(_ group: OrganizeGroup) -> AlbumTargetMatcher.RegistryLink {
        AlbumTargetMatcher.RegistryLink(key: group.key, kind: group.kind, members: Set(group.memberIds),
                                        albumIds: group.albumIds)
    }
}
