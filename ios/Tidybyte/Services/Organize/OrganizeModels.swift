import Foundation

// Shared contract for "Organize into Albums". Engines produce candidates,
// `OrganizeServicing` turns them into proposals and writes albums, and the
// UI only talks to `OrganizeServicing`.

/// The kind of a proposed album. Also the section a proposal is listed in.
enum OrganizeKind: String, Codable, CaseIterable, Sendable {
    case trip, event, person, pet, activity, thing, document, screenshots, category
}

/// What an engine knows about a proposed album, for titles and row details.
struct OrganizeFacts: Codable, Hashable, Sendable {
    var placeName: String?
    var firstDate: Date?
    var lastDate: Date?
    var topLabels: [String] = []
    /// Shown as "Less certain"; such proposals never start selected.
    var isLessCertain = false
}

/// One proposed album from any engine, before matching.
struct OrganizeCandidate: Identifiable, Hashable, Sendable {
    var id: String { key }
    let kind: OrganizeKind
    /// Stable engine key, for example "smartCategory.food" or "trip.<hash>".
    let key: String
    /// Suggested, already localized title.
    var title: String
    /// Members, newest first. No duplicates.
    let assetIds: [String]
    var facts: OrganizeFacts
}

/// An album photos can be added to: a regular or imported user album that
/// allows adding content. Never smart, shared, synced or My Photo Stream.
struct AlbumTargetInfo: Identifiable, Hashable, Sendable {
    let id: String
    let title: String
    let count: Int
}

enum AlbumTarget: Hashable, Sendable {
    case newAlbum
    case existing(albumId: String, title: String)
}

enum MatchReason: String, Codable, Sendable {
    /// TidyByte created or filled this album for the same group before.
    case madeByTidyByte
    /// Most of the candidate's photos are already in this album.
    case overlap
    /// Same normalized title; offered as an option, never the default.
    case titleMatch
}

/// A candidate after matching, as the review screen edits it.
struct OrganizeProposal: Identifiable, Hashable, Sendable {
    var id: String { candidate.key }
    let candidate: OrganizeCandidate
    var title: String
    var isSelected: Bool
    var target: AlbumTarget
    var targetReason: MatchReason?
    /// Other albums worth offering (title matches), most likely first.
    var alternatives: [AlbumTargetInfo]
    /// Photos the user removed from this proposal. Never re-added later.
    var excludedIds: Set<String>
    /// Photos a write would add: members not excluded and not already in the target.
    var addCount: Int
    /// True when every member is already in `target`; nothing to write.
    var isAlreadyComplete: Bool { addCount == 0 }
}

struct OrganizeWritePlan: Sendable {
    struct Item: Sendable {
        let groupKey: String
        let kind: OrganizeKind
        let title: String
        let target: AlbumTarget
        /// Members minus excluded ids.
        let assetIds: [String]
        let excludedIds: [String]
    }
    var items: [Item]
    /// Put newly created albums in a top-level "TidyByte" folder.
    var useFolder: Bool
    /// Appends this write to the journal run with this id, so one Undo reverses
    /// every write of the review. Nil starts a new run.
    var continuesRunId: UUID? = nil
}

/// A group whose album write failed after one retry. Retry matches it by `key`.
struct OrganizeFailedGroup: Sendable, Equatable {
    let key: String
    let title: String
}

struct OrganizeWriteProgress: Sendable, Equatable {
    let albumTitle: String
    let albumIndex: Int
    let albumCount: Int
    let addedInAlbum: Int
    let totalInAlbum: Int
}

struct OrganizeRunResult: Sendable, Equatable {
    let runId: UUID
    let createdAlbums: Int
    let updatedAlbums: Int
    let addedPhotos: Int
    /// Groups whose album write failed after one retry.
    let failedGroups: [OrganizeFailedGroup]
    /// Photos no longer in the library at write time.
    let skippedMissing: Int
    /// The run stopped early: the user tapped Stop or declined a Photos prompt.
    let wasStopped: Bool
    /// The user declined the Photos permission prompt.
    var wasDeclined = false
    /// Albums this run created, by group key. A retry adds to these instead of creating again.
    var createdAlbumIds: [String: String] = [:]
    /// Existing albums this run added photos to.
    var updatedAlbumIds: Set<String> = []
}

/// What the result screen shows for a run.
enum OrganizeResultOutcome: Equatable, Sendable {
    case success, stopped, declined, partialFailure
}

struct OrganizeUndoPreview: Sendable, Equatable {
    let runId: UUID
    let photosToRemove: Int
    let albumsUpdated: Int
    let albumsToDelete: Int
    /// Created albums that now hold photos the user added; they are kept.
    let albumsKept: Int
}

struct OrganizeUndoResult: Sendable, Equatable {
    let photosRemoved: Int
    let albumsDeleted: Int
    let albumsKept: Int
}

/// Everything the Organize UI needs. `OrganizeService` implements it; tests
/// and previews use a fake.
protocol OrganizeServicing: Sendable {
    /// Matches candidates against existing albums and the registry.
    /// Dismissed groups that have not grown by 50% are left out.
    func proposals(for candidates: [OrganizeCandidate]) async throws -> [OrganizeProposal]
    /// Albums the user may pick as a target.
    func eligibleTargets() async throws -> [AlbumTargetInfo]
    /// Recomputes `addCount`, `isAlreadyComplete` and `targetReason` for a new target.
    func retarget(_ proposal: OrganizeProposal, to target: AlbumTarget) async throws -> OrganizeProposal
    func dismiss(_ proposal: OrganizeProposal) async
    /// True when TidyByte has created an album for a group of `kind`. Reads the registry only.
    func hasAlbums(kind: OrganizeKind) async -> Bool
    func write(_ plan: OrganizeWritePlan,
               progress: @escaping @Sendable (OrganizeWriteProgress) -> Void) async throws -> OrganizeRunResult
    /// Stops after the current transaction.
    func requestStop() async
    func lastRunUndoPreview() async -> OrganizeUndoPreview?
    func undoLastRun() async throws -> OrganizeUndoResult
}
