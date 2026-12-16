import Foundation
import Observation

// MARK: - Presentation helpers

extension OrganizeKind {
    /// Section title in the review list.
    var title: String {
        switch self {
        case .trip: L10n.string("Trips")
        case .event: L10n.string("Events")
        case .person: L10n.string("People")
        case .pet: L10n.string("Pets")
        case .activity: L10n.string("Activities")
        case .thing: L10n.string("Things")
        case .document: L10n.string("Documents")
        case .screenshots: L10n.string("Screenshots")
        case .category: L10n.string("Categories")
        }
    }
}

/// Counted copy for Organize. Singular and plural are chosen in code, so the
/// English reads correctly for every count without a catalog plural variation.
enum OrganizeText {
    static func albumCount(_ count: Int) -> String {
        count == 1 ? L10n.string("1 album") : L10n.format("%lld albums", count)
    }

    static func photoCount(_ count: Int) -> String {
        count == 1 ? L10n.string("1 photo") : L10n.format("%lld photos", count)
    }

    static func existingCount(_ count: Int) -> String {
        count == 1 ? L10n.string("1 existing album") : L10n.format("%lld existing albums", count)
    }

    /// "Jun 9–14", or nil when there is no date. Follows the app language.
    static func dateRange(_ first: Date?, _ last: Date?) -> String? {
        guard let first else { return nil }
        let last = max(first, last ?? first)
        let formatter = DateIntervalFormatter()
        formatter.locale = Formatters.locale()
        let sameYear = Calendar.current.isDate(first, equalTo: last, toGranularity: .year)
        formatter.dateTemplate = sameYear ? "MMMd" : "MMMdyyyy"
        return formatter.string(from: first, to: last)
    }

    /// "412 photos · Jun 9–14" for a row.
    static func caption(count: Int, facts: OrganizeFacts) -> String {
        [photoCount(count), dateRange(facts.firstDate, facts.lastDate)]
            .compactMap { $0 }
            .joined(separator: " · ")
    }

    /// "New album", "Add to “X” · +N", or "Already in “X”".
    static func targetLine(_ proposal: OrganizeProposal) -> String {
        switch proposal.target {
        case .newAlbum:
            return L10n.string("New album")
        case .existing(_, let title):
            if proposal.isAlreadyComplete {
                return L10n.format("Already in “%@”", title)
            }
            return L10n.format("Add to “%@” · +%lld", title, proposal.addCount)
        }
    }

    /// Headline of the confirm sheet. Each shape is one sentence, with the
    /// zero cases handled.
    static func confirmHeadline(newAlbums: Int, existingAlbums: Int, photos: Int) -> String {
        switch (newAlbums > 0, existingAlbums > 0) {
        case (true, true):
            return L10n.format("Create %@ and add %@ to %@",
                               albumCount(newAlbums), photoCount(photos), existingCount(existingAlbums))
        case (true, false):
            return L10n.format("Create %@ with %@", albumCount(newAlbums), photoCount(photos))
        case (false, true):
            return L10n.format("Add %@ to %@", photoCount(photos), existingCount(existingAlbums))
        case (false, false):
            return L10n.string("No albums selected.")
        }
    }

    static func resultSummary(_ result: OrganizeRunResult) -> String {
        var parts: [String] = []
        if result.createdAlbums > 0 {
            parts.append(result.createdAlbums == 1
                         ? L10n.string("1 album created")
                         : L10n.format("%lld albums created", result.createdAlbums))
        }
        if result.addedPhotos > 0 {
            parts.append(L10n.format("%@ added", photoCount(result.addedPhotos)))
        }
        if result.updatedAlbums > 0 {
            parts.append(result.updatedAlbums == 1
                         ? L10n.string("1 album updated")
                         : L10n.format("%lld albums updated", result.updatedAlbums))
        }
        guard !parts.isEmpty else { return L10n.string("No changes were made.") }
        return L10n.format("%@.", parts.joined(separator: " · "))
    }

    /// What the result screen shows. A declined prompt outranks a stop, and a stop
    /// outranks a partial failure.
    static func outcome(_ result: OrganizeRunResult) -> OrganizeResultOutcome {
        if result.wasDeclined { return .declined }
        if result.wasStopped { return .stopped }
        return result.failedGroups.isEmpty ? .success : .partialFailure
    }

    /// The undo alert: what the undo removes, then what it keeps. Each message is one key.
    static func undoMessage(_ preview: OrganizeUndoPreview) -> String {
        let kept = preview.albumsKept > 0
        switch (preview.albumsToDelete > 0, preview.albumsUpdated > 0) {
        case (true, true):
            return kept
                ? L10n.format("Remove %@ from %@ and delete %@ TidyByte created? Photos stay in your library. Albums that now hold photos you added are kept.",
                              photoCount(preview.photosToRemove), albumCount(preview.albumsUpdated), albumCount(preview.albumsToDelete))
                : L10n.format("Remove %@ from %@ and delete %@ TidyByte created? Photos stay in your library.",
                              photoCount(preview.photosToRemove), albumCount(preview.albumsUpdated), albumCount(preview.albumsToDelete))
        case (true, false):
            return kept
                ? L10n.format("Delete %@ TidyByte created? Photos stay in your library. Albums that now hold photos you added are kept.",
                              albumCount(preview.albumsToDelete))
                : L10n.format("Delete %@ TidyByte created? Photos stay in your library.", albumCount(preview.albumsToDelete))
        case (false, true):
            return kept
                ? L10n.format("Remove %@ from %@? Photos stay in your library. Albums that now hold photos you added are kept.",
                              photoCount(preview.photosToRemove), albumCount(preview.albumsUpdated))
                : L10n.format("Remove %@ from %@? Photos stay in your library.",
                              photoCount(preview.photosToRemove), albumCount(preview.albumsUpdated))
        case (false, false):
            return kept
                ? L10n.string("Nothing to undo. Photos stay in your library. Albums that now hold photos you added are kept.")
                : L10n.string("Nothing to undo. Photos stay in your library.")
        }
    }

    /// The summary after an undo. Each message is one key.
    static func undoneSummary(_ result: OrganizeUndoResult) -> String {
        let kept = result.albumsKept > 0
        if result.albumsDeleted > 0 {
            return kept
                ? L10n.format("Removed %@. Deleted %@. Photos stay in your library. Albums that now hold photos you added are kept.",
                              photoCount(result.photosRemoved), albumCount(result.albumsDeleted))
                : L10n.format("Removed %@. Deleted %@. Photos stay in your library.",
                              photoCount(result.photosRemoved), albumCount(result.albumsDeleted))
        }
        return kept
            ? L10n.format("Removed %@. Photos stay in your library. Albums that now hold photos you added are kept.",
                          photoCount(result.photosRemoved))
            : L10n.format("Removed %@. Photos stay in your library.", photoCount(result.photosRemoved))
    }
}

/// One section of the review list. `rows` holds the shown rows only.
struct OrganizeSection: Identifiable {
    let kind: OrganizeKind
    let rows: [OrganizeProposal]
    /// Every proposal of this kind, shown or not.
    let total: Int

    var id: OrganizeKind { kind }
    var hiddenCount: Int { total - rows.count }
}

// MARK: - View model

/// Review state for one Organize run: the proposals, the user's edits, and the
/// write. The views switch on `phase`.
@Observable
@MainActor
final class OrganizeProposalsViewModel {
    enum Phase: Equatable {
        case loading
        case failed(String)
        case review
        case writing
        case result(OrganizeRunResult)
        case undone(OrganizeUndoResult)
    }

    /// Rows shown per section before "Show all".
    static let rowLimit = 8

    let candidates: [OrganizeCandidate]
    let service: any OrganizeServicing
    /// Photo details for the grid and the preview. Injected so tests need no PhotoKit.
    let fetchSummaries: @Sendable ([String]) async -> [String: AssetSummary]

    private(set) var phase: Phase = .loading
    /// Every proposal, sorted once at load so rows do not move during edits.
    private(set) var proposals: [OrganizeProposal] = []
    private(set) var pickerTargets: [AlbumTargetInfo] = []
    private(set) var writeProgress: OrganizeWriteProgress?
    private(set) var undoPreview: OrganizeUndoPreview?
    private(set) var isStopRequested = false
    /// Drives the undo alert.
    var isConfirmingUndo = false
    /// A failure outside the write, such as a recount that did not land.
    var errorMessage: String?
    /// nil follows the default rule: on when two or more albums are new.
    var folderOverride: Bool?
    private var expandedKinds: Set<OrganizeKind> = []
    private var lastPlan: OrganizeWritePlan?

    init(candidates: [OrganizeCandidate],
         service: any OrganizeServicing,
         fetchSummaries: @escaping @Sendable ([String]) async -> [String: AssetSummary]) {
        self.candidates = candidates
        self.service = service
        self.fetchSummaries = fetchSummaries
    }

    // MARK: Loading

    func loadIfNeeded() async {
        if phase == .loading { await load() }
    }

    func load() async {
        phase = .loading
        do {
            let found = try await service.proposals(for: candidates)
            proposals = found.map(Self.normalized).sorted(by: Self.isOrdered)
            phase = .review
        } catch {
            phase = .failed(error.localizedDescription)
        }
    }

    /// Less certain and already-complete proposals start unselected, whatever
    /// the service returned.
    private static func normalized(_ proposal: OrganizeProposal) -> OrganizeProposal {
        var result = proposal
        result.isSelected = !proposal.isAlreadyComplete && !proposal.candidate.facts.isLessCertain
        return result
    }

    /// Kind order, then the most photos first, then the key for a stable order.
    private static func isOrdered(_ lhs: OrganizeProposal, _ rhs: OrganizeProposal) -> Bool {
        let lhsKind = OrganizeKind.allCases.firstIndex(of: lhs.candidate.kind) ?? 0
        let rhsKind = OrganizeKind.allCases.firstIndex(of: rhs.candidate.kind) ?? 0
        if lhsKind != rhsKind { return lhsKind < rhsKind }
        let lhsCount = lhs.candidate.assetIds.count
        let rhsCount = rhs.candidate.assetIds.count
        if lhsCount != rhsCount { return lhsCount > rhsCount }
        return lhs.id < rhs.id
    }

    // MARK: Sections and counts

    var sections: [OrganizeSection] {
        OrganizeKind.allCases.compactMap { kind in
            let rows = proposals.filter { $0.candidate.kind == kind }
            guard !rows.isEmpty else { return nil }
            let shown = expandedKinds.contains(kind) ? rows : Array(rows.prefix(Self.rowLimit))
            return OrganizeSection(kind: kind, rows: shown, total: rows.count)
        }
    }

    func expand(_ kind: OrganizeKind) {
        expandedKinds.insert(kind)
    }

    var selected: [OrganizeProposal] { proposals.filter(\.isSelected) }

    var selectedCount: Int { selected.count }

    var newAlbumCount: Int { selected.filter { $0.target == .newAlbum }.count }

    /// Distinct existing albums the selection adds to.
    var existingAlbumCount: Int {
        Set(selected.compactMap { Self.albumId(of: $0.target) }).count
    }

    /// Photos the write adds, across selected proposals.
    var addedPhotoCount: Int { selected.reduce(0) { $0 + $1.addCount } }

    var defaultUseFolder: Bool { newAlbumCount >= 2 }

    var useFolder: Bool { folderOverride ?? defaultUseFolder }

    /// The fraction of the whole run done, kept in 0...1. The index base is not
    /// fixed by the contract, so the clamp covers both bases.
    var writeFraction: Double {
        guard let progress = writeProgress, progress.albumCount > 0 else { return 0 }
        let within = progress.totalInAlbum > 0
            ? Double(progress.addedInAlbum) / Double(progress.totalInAlbum)
            : 0
        let done = Double(progress.albumIndex - 1) + within
        return min(max(done / Double(progress.albumCount), 0), 1)
    }

    var runResult: OrganizeRunResult? {
        if case .result(let result) = phase { return result }
        return nil
    }

    var undoAlertMessage: String {
        undoPreview.map(OrganizeText.undoMessage) ?? ""
    }

    // MARK: Edits

    func toggleSelection(_ id: String) {
        guard let position = index(of: id), !proposals[position].isAlreadyComplete else { return }
        proposals[position].isSelected.toggle()
    }

    func setTitle(_ id: String, to title: String) {
        guard let position = index(of: id) else { return }
        proposals[position].title = title
    }

    /// Adds a photo back or removes it from one proposal. The service recounts
    /// the adds, because only it knows which photos the target already holds.
    func toggleExclusion(_ id: String, photoId: String) async {
        guard let position = index(of: id) else { return }
        var updated = proposals[position]
        if updated.excludedIds.contains(photoId) {
            updated.excludedIds.remove(photoId)
        } else {
            updated.excludedIds.insert(photoId)
        }
        proposals[position] = updated
        do {
            try await recount(id, to: updated.target)
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    /// Moves a proposal to another target. Returns nil on success, or the
    /// message the target picker shows.
    func choose(_ target: AlbumTarget, for id: String) async -> String? {
        if case .existing(let albumId, _) = target, claimedAlbumIds(except: id).contains(albumId) {
            return L10n.string("Another album in this review already uses this album.")
        }
        do {
            try await recount(id, to: target)
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    /// The picker's album choice. Maps the picked id to its title from the list
    /// the picker showed.
    func chooseExistingAlbum(_ albumId: String, for id: String) async -> String? {
        let title = pickerTargets.first { $0.id == albumId }?.title ?? ""
        return await choose(.existing(albumId: albumId, title: title), for: id)
    }

    /// The picker's "New Album" row. The picker dismisses at once, so the
    /// recount runs on its own task.
    func chooseNewAlbum(for id: String) {
        Task {
            if let message = await choose(.newAlbum, for: id) {
                errorMessage = message
            }
        }
    }

    func dismiss(_ id: String) async {
        guard let position = index(of: id) else { return }
        let proposal = proposals.remove(at: position)
        await service.dismiss(proposal)
    }

    /// Albums for the target picker of one row. Keeps the full list, so a picked id
    /// maps to a title. Albums that another row already uses are left out.
    func pickerAlbums(for proposalId: String) async -> [AlbumInfo] {
        do {
            pickerTargets = try await service.eligibleTargets()
        } catch {
            pickerTargets = []
            errorMessage = error.localizedDescription
        }
        let taken = claimedAlbumIds(except: proposalId)
        return pickerTargets.filter { !taken.contains($0.id) }.map {
            AlbumInfo(id: $0.id, title: $0.title, count: $0.count, type: .userAlbum)
        }
    }

    // MARK: Write

    func write() async {
        guard phase == .review, selectedCount > 0 else { return }
        let plan = makePlan()
        guard let result = await run(plan) else {
            phase = .review
            return
        }
        lastPlan = plan
        undoPreview = await service.lastRunUndoPreview()
        phase = .result(result)
    }

    /// Writes the failed groups of the last run again, in the same journal run, so
    /// one Undo reverses both writes. A group whose album this run already made
    /// adds to that album. A second create would duplicate it.
    func retryFailed() async {
        guard case .result(let first) = phase, let plan = lastPlan else { return }
        let failedKeys = Set(first.failedGroups.map(\.key))
        let items = plan.items.filter { failedKeys.contains($0.groupKey) }.map { item -> OrganizeWritePlan.Item in
            guard let albumId = first.createdAlbumIds[item.groupKey] else { return item }
            return OrganizeWritePlan.Item(groupKey: item.groupKey, kind: item.kind, title: item.title,
                                          target: .existing(albumId: albumId, title: item.title),
                                          assetIds: item.assetIds, excludedIds: item.excludedIds)
        }
        guard !items.isEmpty else { return }
        let retry = OrganizeWritePlan(items: items, useFolder: plan.useFolder, continuesRunId: first.runId)
        guard let second = await run(retry) else {
            phase = .result(first)
            return
        }
        lastPlan = retry
        undoPreview = await service.lastRunUndoPreview()
        phase = .result(Self.combined(first, second))
    }

    /// Fetches the undo preview as the alert opens, so the alert shows the library as it is now.
    func prepareUndo() async {
        undoPreview = await service.lastRunUndoPreview()
        if undoPreview != nil { isConfirmingUndo = true }
    }

    func requestStop() async {
        guard phase == .writing else { return }
        isStopRequested = true
        await service.requestStop()
    }

    func undo() async {
        isConfirmingUndo = false
        do {
            let result = try await service.undoLastRun()
            undoPreview = nil
            phase = .undone(result)
        } catch {
            errorMessage = error.localizedDescription
        }
    }

    /// Runs one write. Progress arrives through a stream that finishes before
    /// the result is returned, so no update can land after the result.
    /// Returns nil on failure, with `errorMessage` set. The caller sets `phase`.
    private func run(_ plan: OrganizeWritePlan) async -> OrganizeRunResult? {
        phase = .writing
        writeProgress = nil
        isStopRequested = false
        errorMessage = nil
        let (updates, continuation) = AsyncStream.makeStream(of: OrganizeWriteProgress.self)
        let consumer = Task { @MainActor [weak self] in
            for await update in updates {
                self?.writeProgress = update
            }
        }
        let result: OrganizeRunResult
        do {
            result = try await service.write(plan) { continuation.yield($0) }
        } catch {
            continuation.finish()
            await consumer.value
            errorMessage = error.localizedDescription
            return nil
        }
        continuation.finish()
        await consumer.value
        return result
    }

    private func makePlan() -> OrganizeWritePlan {
        let items = selected.map { proposal -> OrganizeWritePlan.Item in
            let title = proposal.title.trimmingCharacters(in: .whitespacesAndNewlines)
            return OrganizeWritePlan.Item(
                groupKey: proposal.candidate.key,
                kind: proposal.candidate.kind,
                title: title.isEmpty ? proposal.candidate.title : title,
                target: proposal.target,
                assetIds: proposal.candidate.assetIds.filter { !proposal.excludedIds.contains($0) },
                excludedIds: proposal.excludedIds.sorted()
            )
        }
        return OrganizeWritePlan(items: items, useFolder: useFolder)
    }

    /// Adds two writes of one run. Albums are counted once each, so the counts
    /// match what Undo reverses.
    private static func combined(_ first: OrganizeRunResult, _ second: OrganizeRunResult) -> OrganizeRunResult {
        let created = first.createdAlbumIds.merging(second.createdAlbumIds) { old, _ in old }
        let updated = first.updatedAlbumIds.union(second.updatedAlbumIds)
        return OrganizeRunResult(
            runId: second.runId,
            createdAlbums: created.count,
            updatedAlbums: updated.count,
            addedPhotos: first.addedPhotos + second.addedPhotos,
            failedGroups: second.failedGroups,
            skippedMissing: first.skippedMissing + second.skippedMissing,
            wasStopped: first.wasStopped || second.wasStopped,
            wasDeclined: second.wasDeclined,
            createdAlbumIds: created,
            updatedAlbumIds: updated
        )
    }

    // MARK: Recount

    /// Asks the service to recount one proposal for `target`. The user's own
    /// state (title, selection, exclusions) stays. If exclusions change while
    /// the service counts, it counts again, so the last answer is never stale.
    private func recount(_ id: String, to target: AlbumTarget) async throws {
        var target = target
        while let position = index(of: id) {
            let request = proposals[position]
            let fresh = try await service.retarget(request, to: target)
            guard let current = self.index(of: id) else { return }
            var next = fresh
            next.title = proposals[current].title
            next.excludedIds = proposals[current].excludedIds
            next.isSelected = proposals[current].isSelected && !fresh.isAlreadyComplete
            proposals[current] = next
            if proposals[current].excludedIds == request.excludedIds { return }
            target = proposals[current].target
        }
    }

    // MARK: Helpers

    private func index(of id: String) -> Int? {
        proposals.firstIndex { $0.id == id }
    }

    /// Albums that the other rows target.
    private func claimedAlbumIds(except id: String) -> Set<String> {
        Set(proposals.filter { $0.id != id }.compactMap { Self.albumId(of: $0.target) })
    }

    private static func albumId(of target: AlbumTarget) -> String? {
        if case .existing(let albumId, _) = target { return albumId }
        return nil
    }
}
