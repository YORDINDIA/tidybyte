import Foundation

/// Chooses the album each proposal writes to. Pure: it reads value snapshots of
/// the library and the registry, and writes nothing.
///
/// Thresholds use integers, so the edges are exact. `2·inter ≥ union` is
/// Jaccard ≥ 0.5, `5·inter ≥ 4·|C|` is coverage ≥ 0.8, and `5·inter ≥ |C|` is
/// coverage ≥ 0.2.
enum AlbumTargetMatcher {
    struct Candidate: Sendable {
        let key: String
        let kind: OrganizeKind
        let title: String
        let members: Set<String>
    }

    /// An album that accepts photos, with its members.
    struct Album: Sendable {
        let id: String
        let title: String
        let members: Set<String>
    }

    /// A group the registry remembers, with the albums TidyByte used for it.
    struct RegistryLink: Sendable {
        let key: String
        let kind: OrganizeKind
        let members: Set<String>
        let albumIds: [String]
    }

    struct Decision: Equatable, Sendable {
        let key: String
        let target: AlbumTarget
        /// Title for a new album, with " (2)" style suffixes on collision. nil for an existing album.
        let newTitle: String?
        let reason: MatchReason?
        let alternatives: [AlbumTargetInfo]
    }

    struct Overlap: Equatable, Sendable {
        let inter: Int
        let union: Int
        let candidateCount: Int
        let albumCount: Int

        var jaccard: Double { union == 0 ? 0 : Double(inter) / Double(union) }
        var coverage: Double { candidateCount == 0 ? 0 : Double(inter) / Double(candidateCount) }
    }

    /// Two titles are the same when they fold to the same words. Case,
    /// diacritics and full-width forms do not count.
    static func normalizeTitle(_ title: String) -> String {
        title.folding(options: [.diacriticInsensitive, .caseInsensitive, .widthInsensitive], locale: nil)
            .split(whereSeparator: { !$0.isLetter && !$0.isNumber })
            .joined(separator: " ")
    }

    static func overlap(_ candidate: Set<String>, _ album: Set<String>) -> Overlap {
        let inter = candidate.intersection(album).count
        return Overlap(inter: inter, union: candidate.count + album.count - inter,
                       candidateCount: candidate.count, albumCount: album.count)
    }

    /// A candidate fully inside the album matches at any album size. Otherwise
    /// Jaccard ≥ 0.5, or coverage ≥ 0.8 with the album at most twice the candidate.
    static func isStrong(_ o: Overlap) -> Bool {
        guard o.inter > 0 else { return false }
        if o.inter == o.candidateCount { return true }
        guard o.albumCount <= 2 * o.candidateCount else { return false }
        return 2 * o.inter >= o.union || 5 * o.inter >= 4 * o.candidateCount
    }

    /// Offered as an option when the titles match: coverage ≥ 0.2, not a superset.
    static func isTitleAlternative(_ o: Overlap) -> Bool {
        o.inter > 0 && o.albumCount <= 2 * o.candidateCount && 5 * o.inter >= o.candidateCount
    }

    /// Photos a write would add: members, minus excluded ids, minus those already in the target.
    static func addCount(members: Set<String>, excluded: Set<String>, targetMembers: Set<String>) -> Int {
        members.subtracting(excluded).subtracting(targetMembers).count
    }

    /// Whether a registry group is the same group as a candidate: same key, or Jaccard ≥ 0.5.
    static func isLinked(_ candidate: Candidate, _ link: RegistryLink) -> Bool {
        guard link.kind == candidate.kind else { return false }
        if link.key == candidate.key { return true }
        let o = overlap(candidate.members, link.members)
        return o.inter > 0 && 2 * o.inter >= o.union
    }

    /// Why `album` would be offered for `members`: `.overlap`, `.titleMatch`, or nil.
    static func reason(candidateTitle: String, members: Set<String>, album: Album) -> MatchReason? {
        let o = overlap(members, album.members)
        if isStrong(o) { return .overlap }
        if normalizeTitle(album.title) == normalizeTitle(candidateTitle), isTitleAlternative(o) { return .titleMatch }
        return nil
    }

    /// Decides one target per candidate, in input order. Rules, in order:
    /// a registry album for the group, then the strongest overlap, then a
    /// title match as an option only. When two candidates pick the same album,
    /// the stronger keeps it and the other becomes new. New titles that collide
    /// with `takenTitles` get " (2)", " (3)".
    static func decide(candidates: [Candidate], albums: [Album], links: [RegistryLink], takenTitles: [String]) -> [Decision] {
        let albumsById = Dictionary(albums.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var picks: [Pick?] = candidates.map { pick(for: $0, albums: albums, albumsById: albumsById, links: links) }

        // One album per run: the strongest pick keeps it, the others become new.
        var holder: [String: Int] = [:]
        for index in picks.indices {
            guard let pick = picks[index] else { continue }
            guard let current = holder[pick.albumId] else {
                holder[pick.albumId] = index
                continue
            }
            if let existing = picks[current], outranks(pick, existing) {
                picks[current] = nil
                holder[pick.albumId] = index
            } else {
                picks[index] = nil
            }
        }
        let claimed = Set(picks.compactMap { $0?.albumId })
        let normalizedAlbumTitles = albums.map { normalizeTitle($0.title) }

        var taken = Set(takenTitles.map(normalizeTitle))
        var decisions: [Decision] = []
        for (index, candidate) in candidates.enumerated() {
            let pick = picks[index]
            let excluded = claimed.subtracting(pick.map { [$0.albumId] } ?? [])
            let alternatives = titleAlternatives(for: candidate, albums: albums, normalizedTitles: normalizedAlbumTitles, excluding: excluded)

            var newTitle: String?
            if pick == nil {
                var title = candidate.title
                var number = 1
                while taken.contains(normalizeTitle(title)) {
                    number += 1
                    title = "\(candidate.title) (\(number))"
                }
                taken.insert(normalizeTitle(title))
                newTitle = title
            }

            let target: AlbumTarget = pick.map { .existing(albumId: $0.albumId, title: $0.title) } ?? .newAlbum
            decisions.append(Decision(key: candidate.key, target: target, newTitle: newTitle,
                                      reason: pick?.reason, alternatives: alternatives))
        }
        return decisions
    }

    // MARK: - Private

    private struct Pick {
        let albumId: String
        let title: String
        let reason: MatchReason
        /// 2 for a registry link, 1 for an overlap. Registry links outrank overlaps.
        let rank: Int
        let overlap: Overlap
        let key: String
    }

    private static func pick(for candidate: Candidate, albums: [Album], albumsById: [String: Album],
                             links: [RegistryLink]) -> Pick? {
        let ordered = links.filter { $0.kind == candidate.kind && $0.key == candidate.key }
            + links.filter { $0.key != candidate.key && isLinked(candidate, $0) }
        for link in ordered {
            if let albumId = link.albumIds.first(where: { albumsById[$0] != nil }), let album = albumsById[albumId] {
                return Pick(albumId: album.id, title: album.title, reason: .madeByTidyByte, rank: 2,
                            overlap: overlap(candidate.members, album.members), key: candidate.key)
            }
        }
        // shortcut: all-pairs set intersection, prefiltered by size. Upgrade to an
        // inverted index if a library has more than a few hundred target albums.
        var best: (album: Album, overlap: Overlap)?
        for album in albums where !album.members.isEmpty {
            let o = overlap(candidate.members, album.members)
            guard isStrong(o) else { continue }
            if let current = best, !betterOverlap((album, o), than: current) { continue }
            best = (album, o)
        }
        guard let best else { return nil }
        return Pick(albumId: best.album.id, title: best.album.title, reason: .overlap, rank: 1,
                    overlap: best.overlap, key: candidate.key)
    }

    private static func betterOverlap(_ a: (album: Album, overlap: Overlap),
                                      than b: (album: Album, overlap: Overlap)) -> Bool {
        if a.overlap.jaccard != b.overlap.jaccard { return a.overlap.jaccard > b.overlap.jaccard }
        if a.overlap.coverage != b.overlap.coverage { return a.overlap.coverage > b.overlap.coverage }
        return a.album.id < b.album.id
    }

    private static func outranks(_ a: Pick, _ b: Pick) -> Bool {
        if a.rank != b.rank { return a.rank > b.rank }
        if a.overlap.jaccard != b.overlap.jaccard { return a.overlap.jaccard > b.overlap.jaccard }
        if a.overlap.coverage != b.overlap.coverage { return a.overlap.coverage > b.overlap.coverage }
        return a.key < b.key
    }

    private static func titleAlternatives(for candidate: Candidate, albums: [Album], normalizedTitles: [String],
                                          excluding excluded: Set<String>) -> [AlbumTargetInfo] {
        let title = normalizeTitle(candidate.title)
        var matches: [(info: AlbumTargetInfo, coverage: Double)] = []
        for (index, album) in albums.enumerated() where normalizedTitles[index] == title && !excluded.contains(album.id) {
            let o = overlap(candidate.members, album.members)
            guard album.members.count <= 2 * candidate.members.count, isTitleAlternative(o) else { continue }
            matches.append((AlbumTargetInfo(id: album.id, title: album.title, count: album.members.count), o.coverage))
        }
        return matches.sorted { lhs, rhs in
            lhs.coverage != rhs.coverage ? lhs.coverage > rhs.coverage : lhs.info.id < rhs.info.id
        }.map(\.info)
    }
}
