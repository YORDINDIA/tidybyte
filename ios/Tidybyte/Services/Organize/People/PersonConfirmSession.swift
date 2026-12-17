import Foundation

/// The confirm loop for one person, as pure state. The caller ranks the faces
/// after each page and passes the ranking in, so the rules can be tested alone.
///
/// A page shows the best-ranked faces that are neither confirmed nor rejected.
/// Faces the user does not mark wrong are confirmed when the page is committed.
struct PersonConfirmSession: Equatable {
    enum Status: Equatable {
        /// The user can keep confirming pages.
        case confirming
        /// The first page had too few matches. The flow stops, and no album can be made.
        case notEnoughMatches
        /// A page had too few matches, or no faces are left. The flow stops.
        case noMoreMatches
    }

    static let pageSize = 24
    /// Page-1 gate: at least this many matches on the first page, or every face on it when the page is smaller.
    static let firstPageMinimum = 12
    /// A page with fewer matches than this stops the loop.
    static let stopBelow = 3

    private(set) var status: Status = .confirming
    /// Face keys confirmed by committed pages. Seed faces join once their page is committed.
    private(set) var confirmed: Set<String>
    /// Face keys marked wrong. Never shown again for this person.
    private(set) var rejected: Set<String> = []
    /// The faces on the current page, best match first.
    private(set) var page: [FaceItem] = []
    /// Keys the user tapped as wrong on the current page.
    private(set) var markedWrong: Set<String> = []
    /// Pages committed so far.
    private(set) var committedPages = 0
    /// Seed faces not decided yet. They lead the first page, so the user sees them before anything is confirmed.
    private(set) var pendingSeed: [FaceItem]

    /// `saved` is the person's record from an earlier session. Its confirmed and rejected faces carry over.
    init(seed: [FaceItem], saved: FaceStore.PersonRecord? = nil) {
        let confirmedKeys = Set(saved?.confirmedKeys ?? [])
        let rejectedKeys = Set(saved?.rejectedKeys ?? [])
        confirmed = confirmedKeys
        rejected = rejectedKeys
        pendingSeed = seed.prefix(Self.pageSize).filter { !confirmedKeys.contains($0.key) && !rejectedKeys.contains($0.key) }
        committedPages = saved == nil ? 0 : 1
    }

    /// Matches on the current page: the faces the user has not marked wrong.
    var matchesOnPage: Int { page.count - markedWrong.count }

    /// True when the user can create an album from the confirmed faces: once a page has
    /// passed the gate, or when the loop stopped before any page was committed.
    var canCreateAlbum: Bool {
        status != .notEnoughMatches && !confirmed.isEmpty && (committedPages > 0 || status == .noMoreMatches)
    }

    mutating func toggleWrong(_ key: String) {
        guard status == .confirming, page.contains(where: { $0.key == key }) else { return }
        if !markedWrong.insert(key).inserted {
            markedWrong.remove(key)
        }
    }

    /// Shows the next page: the undecided seed faces first, then the ranking, nearest first.
    mutating func showPage(from ranking: [FaceItem]) {
        let excluded = confirmed.union(rejected)
        let seeds = pendingSeed.filter { !excluded.contains($0.key) }
        let seedKeys = Set(seeds.map(\.key))
        let rest = ranking.lazy.filter { !excluded.contains($0.key) && !seedKeys.contains($0.key) }
        page = seeds + Array(rest.prefix(Self.pageSize - seeds.count))
        markedWrong = []
        if page.isEmpty { status = .noMoreMatches }
    }

    /// Confirms the unmarked faces of the page and rejects the marked ones, then sets the status.
    mutating func commitPage() {
        guard status == .confirming else { return }
        let matches = matchesOnPage
        let shown = page.count
        for face in page {
            if markedWrong.contains(face.key) {
                rejected.insert(face.key)
            } else {
                confirmed.insert(face.key)
            }
        }
        committedPages += 1
        pendingSeed = []
        page = []
        markedWrong = []
        if committedPages == 1, matches < min(Self.firstPageMinimum, shown) {
            status = .notEnoughMatches
        } else if matches < Self.stopBelow {
            status = .noMoreMatches
        }
    }
}

/// The album proposal for a confirmed person. It goes through the same review,
/// write and undo path as every other Organize album.
enum PersonAlbum {
    /// Confirmed photos, newest first, one entry per photo. nil when the name is empty or no photo is confirmed.
    static func candidate(id: UUID, name: String, confirmed faces: [FaceItem]) -> OrganizeCandidate? {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        var seen = Set<String>()
        let photos = faces
            .sorted { ($0.creationDate ?? .distantPast, $0.assetId) > ($1.creationDate ?? .distantPast, $1.assetId) }
            .filter { seen.insert($0.assetId).inserted }
        guard !title.isEmpty, !photos.isEmpty else { return nil }
        let dates = photos.compactMap(\.creationDate)
        return OrganizeCandidate(
            kind: .person,
            key: "person.\(id.uuidString)",
            title: title,
            assetIds: photos.map(\.assetId),
            facts: OrganizeFacts(firstDate: dates.min(), lastDate: dates.max(), isLessCertain: true)
        )
    }
}
