import Foundation
@testable import Tidybyte

/// A scripted `OrganizeServicing`. It recounts retargets the way the real
/// service must: adds are the members minus exclusions minus what the target
/// already holds. An actor, so the fake needs no `@unchecked Sendable`.
actor FakeOrganizeService: OrganizeServicing {
    private let seeded: [OrganizeProposal]
    private let targets: [AlbumTargetInfo]
    private let albumMembers: [String: Set<String>]

    private var proposalsError: (any Error)?
    private var writeError: (any Error)?
    private var undoError: (any Error)?
    /// Group keys whose album write fails in the next run.
    private var failingKeys: Set<String> = []
    private var holdsWrites = false
    private var gate: CheckedContinuation<Void, Never>?
    private var lastRun: (plan: OrganizeWritePlan, result: OrganizeRunResult)?
    private var albumsExist = false
    /// Nil means no override. A set value, even nil, replaces the computed preview.
    private var previewOverride: OrganizeUndoPreview??

    private(set) var writtenPlans: [OrganizeWritePlan] = []
    private(set) var dismissedIds: [String] = []
    private(set) var stopRequestCount = 0
    private(set) var recountCount = 0
    private(set) var undoCount = 0

    init(proposals: [OrganizeProposal] = [],
         targets: [AlbumTargetInfo] = [],
         albumMembers: [String: Set<String>] = [:]) {
        self.seeded = proposals
        self.targets = targets
        self.albumMembers = albumMembers
    }

    // MARK: Scripting

    func failProposals(with error: (any Error)?) {
        proposalsError = error
    }

    func failWrites(with error: (any Error)?) {
        writeError = error
    }

    func failUndo(with error: (any Error)?) {
        undoError = error
    }

    func setFailingKeys(_ keys: Set<String>) {
        failingKeys = keys
    }

    func setHasAlbums(_ value: Bool) {
        albumsExist = value
    }

    /// Replaces the undo preview, as a change to the library would.
    func setUndoPreview(_ preview: OrganizeUndoPreview?) {
        previewOverride = .some(preview)
    }

    /// Makes `write` wait until `releaseWrite()`, so a test can observe the writing phase.
    func holdWrites() {
        holdsWrites = true
    }

    func releaseWrite() {
        holdsWrites = false
        gate?.resume()
        gate = nil
    }

    // MARK: OrganizeServicing

    func proposals(for candidates: [OrganizeCandidate]) async throws -> [OrganizeProposal] {
        if let proposalsError { throw proposalsError }
        let keys = Set(candidates.map(\.key))
        return seeded.filter { keys.contains($0.id) }
    }

    func eligibleTargets() async throws -> [AlbumTargetInfo] {
        targets
    }

    func retarget(_ proposal: OrganizeProposal, to target: AlbumTarget) async throws -> OrganizeProposal {
        recountCount += 1
        var next = proposal
        next.target = target
        let adds = Set(proposal.candidate.assetIds).subtracting(proposal.excludedIds)
        switch target {
        case .newAlbum:
            next.targetReason = nil
            next.addCount = adds.count
        case .existing(let albumId, _):
            next.targetReason = .overlap
            next.addCount = adds.subtracting(albumMembers[albumId] ?? []).count
        }
        return next
    }

    func dismiss(_ proposal: OrganizeProposal) async {
        dismissedIds.append(proposal.id)
    }

    func hasAlbums(kind: OrganizeKind) async -> Bool {
        albumsExist
    }

    func write(_ plan: OrganizeWritePlan,
               progress: @escaping @Sendable (OrganizeWriteProgress) -> Void) async throws -> OrganizeRunResult {
        writtenPlans.append(plan)
        for (offset, item) in plan.items.enumerated() {
            progress(OrganizeWriteProgress(
                albumTitle: item.title,
                albumIndex: offset + 1,
                albumCount: plan.items.count,
                addedInAlbum: item.assetIds.count,
                totalInAlbum: item.assetIds.count))
        }
        if holdsWrites {
            await withCheckedContinuation { gate = $0 }
        }
        if let writeError { throw writeError }
        let failed = plan.items.filter { failingKeys.contains($0.groupKey) }
        let done = plan.items.filter { !failingKeys.contains($0.groupKey) }
        // A new album is made even when its photos fail, as the real service does.
        let created = plan.items.filter { $0.target == .newAlbum }
        let result = OrganizeRunResult(
            runId: plan.continuesRunId ?? UUID(),
            createdAlbums: created.count,
            updatedAlbums: done.filter { $0.target != .newAlbum }.count,
            addedPhotos: done.reduce(0) { $0 + $1.assetIds.count },
            failedGroups: failed.map { OrganizeFailedGroup(key: $0.groupKey, title: $0.title) },
            skippedMissing: 0,
            wasStopped: false,
            wasDeclined: false,
            createdAlbumIds: Dictionary(created.map { ($0.groupKey, "album-\($0.groupKey)") }, uniquingKeysWith: { first, _ in first }),
            updatedAlbumIds: [])
        lastRun = (plan, result)
        return result
    }

    func requestStop() async {
        stopRequestCount += 1
    }

    func lastRunUndoPreview() async -> OrganizeUndoPreview? {
        if let previewOverride { return previewOverride }
        guard let lastRun else { return nil }
        let done = lastRun.plan.items.filter { !failingKeys.contains($0.groupKey) }
        return OrganizeUndoPreview(
            runId: lastRun.result.runId,
            photosToRemove: done.reduce(0) { $0 + $1.assetIds.count },
            albumsUpdated: done.filter { $0.target != .newAlbum }.count,
            albumsToDelete: done.filter { $0.target == .newAlbum }.count,
            albumsKept: 0)
    }

    func undoLastRun() async throws -> OrganizeUndoResult {
        undoCount += 1
        if let undoError { throw undoError }
        guard let preview = await lastRunUndoPreview() else {
            return OrganizeUndoResult(photosRemoved: 0, albumsDeleted: 0, albumsKept: 0)
        }
        lastRun = nil
        previewOverride = nil
        return OrganizeUndoResult(
            photosRemoved: preview.photosToRemove,
            albumsDeleted: preview.albumsToDelete,
            albumsKept: preview.albumsKept)
    }
}

/// Builders for the proposal and candidate values the tests seed.
enum OrganizeFixtures {
    static func candidate(key: String,
                          kind: OrganizeKind = .trip,
                          title: String = "Album",
                          ids: [String],
                          lessCertain: Bool = false) -> OrganizeCandidate {
        OrganizeCandidate(
            kind: kind,
            key: key,
            title: title,
            assetIds: ids,
            facts: OrganizeFacts(firstDate: Date(timeIntervalSince1970: 1_700_000_000),
                                 lastDate: Date(timeIntervalSince1970: 1_700_500_000),
                                 isLessCertain: lessCertain))
    }

    /// `addCount` follows the service rule: members minus exclusions minus the
    /// photos an existing target already holds.
    static func proposal(_ candidate: OrganizeCandidate,
                         target: AlbumTarget = .newAlbum,
                         excluded: Set<String> = [],
                         existingMembers: Set<String> = [],
                         isSelected: Bool = false) -> OrganizeProposal {
        let adds = Set(candidate.assetIds).subtracting(excluded).subtracting(existingMembers)
        return OrganizeProposal(
            candidate: candidate,
            title: candidate.title,
            isSelected: isSelected,
            target: target,
            targetReason: nil,
            alternatives: [],
            excludedIds: excluded,
            addCount: adds.count)
    }

    static func asset(_ id: String, created: Date = Date(timeIntervalSince1970: 1_700_000_000)) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: created,
            modificationDate: nil,
            pixelWidth: 4032,
            pixelHeight: 3024,
            duration: 0,
            fileSize: 3_000_000,
            filename: "\(id).jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true)
    }

    /// Candidate photo ids: `count` ids with the given prefix.
    static func ids(_ prefix: String, _ count: Int) -> [String] {
        (0..<count).map { "\(prefix)-\($0)" }
    }
}
