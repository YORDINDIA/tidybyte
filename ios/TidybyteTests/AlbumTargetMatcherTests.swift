import XCTest
@testable import Tidybyte

final class AlbumTargetMatcherTests: XCTestCase {
    private typealias Matcher = AlbumTargetMatcher

    private func ids(_ range: Range<Int>, _ prefix: String = "p") -> Set<String> {
        Set(range.map { "\(prefix)\($0)" })
    }

    private func candidate(_ members: Set<String>, key: String = "c", title: String = "Trip",
                           kind: OrganizeKind = .trip) -> Matcher.Candidate {
        Matcher.Candidate(key: key, kind: kind, title: title, members: members)
    }

    private func album(_ id: String, title: String = "Other", _ members: Set<String>) -> Matcher.Album {
        Matcher.Album(id: id, title: title, members: members)
    }

    private func decide(_ candidates: [Matcher.Candidate], albums: [Matcher.Album] = [],
                        links: [Matcher.RegistryLink] = [], taken: [String] = []) -> [Matcher.Decision] {
        Matcher.decide(candidates: candidates, albums: albums, links: links, takenTitles: taken)
    }

    // MARK: - Titles

    func testNormalizationIgnoresCaseDiacriticsWidthAndPunctuation() {
        XCTAssertEqual(Matcher.normalizeTitle("Café  Paris!"), "cafe paris")
        XCTAssertEqual(Matcher.normalizeTitle("ＣＡＦＥ - paris"), "cafe paris")
        XCTAssertEqual(Matcher.normalizeTitle("Müller-Trip (2019)"), "muller trip 2019")
        XCTAssertEqual(Matcher.normalizeTitle("  "), "")
    }

    // MARK: - Thresholds

    func testJaccardExactlyHalfMatches() throws {
        // 7 shared, album of 11: union 14, Jaccard 0.5, coverage 0.7 (below 0.8).
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<7).union(ids(100..<104)))
        let d = try XCTUnwrap(decide([c], albums: [a]).first)
        XCTAssertEqual(d.target, .existing(albumId: "a", title: "Other"))
        XCTAssertEqual(d.reason, .overlap)
    }

    func testJaccardJustBelowHalfDoesNotMatch() throws {
        // 6 shared, album of 11: union 15, Jaccard 0.4, coverage 0.6.
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<6).union(ids(100..<105)))
        let d = try XCTUnwrap(decide([c], albums: [a]).first)
        XCTAssertEqual(d.target, .newAlbum)
        XCTAssertNil(d.reason)
    }

    func testCoverageExactlyFourFifthsMatchesWhenAlbumIsAtMostTwiceTheCandidate() throws {
        // 8 of 10 shared, album of 20: Jaccard 0.36, coverage 0.8, album = 2 × candidate.
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<8).union(ids(100..<112)))
        let d = try XCTUnwrap(decide([c], albums: [a]).first)
        XCTAssertEqual(d.target, .existing(albumId: "a", title: "Other"))
        XCTAssertEqual(d.reason, .overlap)
    }

    func testCoverageJustBelowFourFifthsDoesNotMatch() throws {
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<7).union(ids(100..<113)))
        XCTAssertEqual(try XCTUnwrap(decide([c], albums: [a]).first).target, .newAlbum)
    }

    func testAlbumThatHoldsTheWholeCandidateMatchesEvenWhenMuchLarger() throws {
        // 10 of 10 shared, album of 21 (more than twice the candidate).
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<10).union(ids(100..<111)))
        let d = try XCTUnwrap(decide([c], albums: [a]).first)
        XCTAssertEqual(d.target, .existing(albumId: "a", title: "Other"))
    }

    func testLargeAlbumHoldingHalfTheCandidateDoesNotMatch() throws {
        // 5 of 10 shared, album of 26 (more than twice the candidate).
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<5).union(ids(100..<121)))
        XCTAssertEqual(try XCTUnwrap(decide([c], albums: [a]).first).target, .newAlbum)
    }

    func testAlbumOfExactlyTwiceTheCandidateThatContainsItAllIsAlreadyComplete() throws {
        let c = candidate(ids(0..<10))
        let a = album("a", title: "Other", ids(0..<10).union(ids(100..<110)))
        let d = try XCTUnwrap(decide([c], albums: [a]).first)
        XCTAssertEqual(d.target, .existing(albumId: "a", title: "Other"))
        XCTAssertEqual(Matcher.addCount(members: c.members, excluded: [], targetMembers: a.members), 0)
    }

    func testTitleMatchNeedsTwentyPercentCoverageAndIsOnlyAnOption() throws {
        let c = candidate(ids(0..<2, "x").union(ids(0..<8, "z")), title: "Paris")
        let paris = album("paris", title: "PARIS", ids(0..<20, "x"))
        let d = try XCTUnwrap(decide([c], albums: [paris]).first)
        XCTAssertEqual(d.target, .newAlbum)
        XCTAssertNil(d.reason)
        XCTAssertEqual(d.alternatives, [AlbumTargetInfo(id: "paris", title: "PARIS", count: 20)])
    }

    func testTitleMatchBelowTwentyPercentIsNotOffered() throws {
        let c = candidate(ids(0..<1, "x").union(ids(0..<9, "z")), title: "Paris")
        let paris = album("paris", title: "Paris", ids(0..<20, "x"))
        XCTAssertEqual(try XCTUnwrap(decide([c], albums: [paris]).first).alternatives, [])
    }

    func testSupersetAlbumIsNotOfferedAsTitleMatch() throws {
        let c = candidate(ids(0..<10), title: "Paris")
        let paris = album("paris", title: "Paris", ids(0..<30))
        XCTAssertEqual(try XCTUnwrap(decide([c], albums: [paris]).first).alternatives, [])
    }

    // MARK: - Registry

    func testRegistryAlbumWinsOverAStrongerOverlap() throws {
        let c = candidate(ids(0..<10), key: "trip.a")
        let strong = album("strong", title: "Other", ids(0..<10))
        let made = album("made", title: "Other", ids(50..<52))
        let link = Matcher.RegistryLink(key: "trip.a", kind: .trip, members: ids(0..<10), albumIds: ["made"])
        let d = try XCTUnwrap(decide([c], albums: [strong, made], links: [link]).first)
        XCTAssertEqual(d.target, .existing(albumId: "made", title: "Other"))
        XCTAssertEqual(d.reason, .madeByTidyByte)
    }

    func testDeletedRegistryAlbumFallsBackToNew() throws {
        let c = candidate(ids(0..<10), key: "trip.a")
        let link = Matcher.RegistryLink(key: "trip.a", kind: .trip, members: ids(0..<10), albumIds: ["gone"])
        let d = try XCTUnwrap(decide([c], links: [link]).first)
        XCTAssertEqual(d.target, .newAlbum)
        XCTAssertNil(d.reason)
    }

    func testRegistryGroupWithSimilarMembersLinksUnderANewKey() throws {
        let c = candidate(ids(0..<10), key: "trip.new")
        let link = Matcher.RegistryLink(key: "trip.old", kind: .trip, members: ids(0..<10), albumIds: ["made"])
        let made = album("made", title: "Other", ids(0..<10))
        let d = try XCTUnwrap(decide([c], albums: [made], links: [link]).first)
        XCTAssertEqual(d.reason, .madeByTidyByte)
    }

    func testRegistryGroupOfAnotherKindIsNotLinked() throws {
        let c = candidate(ids(0..<10), key: "trip.a", kind: .trip)
        let link = Matcher.RegistryLink(key: "pet.a", kind: .pet, members: ids(0..<10), albumIds: ["made"])
        let made = album("made", title: "Other", ids(0..<10))
        let d = try XCTUnwrap(decide([c], albums: [made], links: [link]).first)
        XCTAssertEqual(d.reason, .overlap)
    }

    // MARK: - One album per run

    func testStrongerCandidateKeepsASharedAlbumInEitherOrder() throws {
        let shared = album("A", title: "Other", ids(0..<10))
        let exact = candidate(ids(0..<10), key: "exact", title: "Beach")
        let partial = candidate(ids(0..<7).union(ids(100..<104)), key: "partial", title: "Beach Day")
        for order in [[exact, partial], [partial, exact]] {
            let decisions = decide(order, albums: [shared])
            let winner = try XCTUnwrap(decisions.first { $0.key == "exact" })
            let loser = try XCTUnwrap(decisions.first { $0.key == "partial" })
            XCTAssertEqual(winner.target, .existing(albumId: "A", title: "Other"))
            XCTAssertEqual(loser.target, .newAlbum)
            XCTAssertEqual(loser.newTitle, "Beach Day")
            XCTAssertFalse(loser.alternatives.contains { $0.id == "A" })
        }
    }

    // MARK: - Titles for new albums

    func testNewTitlesCollidingWithExistingOrEarlierNewTitlesGetSuffixes() {
        let decisions = decide([
            candidate(ids(0..<3), key: "a", title: "Trip"),
            candidate(ids(3..<6), key: "b", title: "trip"),
        ], taken: ["Trip"])
        XCTAssertEqual(decisions.compactMap(\.newTitle), ["Trip (2)", "trip (3)"])
    }

    // MARK: - Add counts

    func testExcludedIdsReduceTheAddCount() {
        let members = ids(0..<10)
        XCTAssertEqual(Matcher.addCount(members: members, excluded: ids(0..<3), targetMembers: []), 7)
        XCTAssertEqual(Matcher.addCount(members: members, excluded: ids(0..<3), targetMembers: ids(3..<5)), 5)
    }

    func testAddCountIsZeroWhenEveryMemberIsAlreadyInTheTarget() {
        XCTAssertEqual(Matcher.addCount(members: ids(0..<5), excluded: [], targetMembers: ids(0..<5)), 0)
    }

    func testReasonForRetargetedAlbum() {
        let members = ids(0..<10)
        XCTAssertEqual(Matcher.reason(candidateTitle: "Trip", members: members, album: album("a", title: "Other", ids(0..<10))), .overlap)
        XCTAssertNil(Matcher.reason(candidateTitle: "Trip", members: members, album: album("b", title: "Other", ids(50..<60))))
        XCTAssertEqual(Matcher.reason(candidateTitle: "trip", members: members,
                                      album: album("c", title: "Trip", ids(0..<2).union(ids(100..<118)))), .titleMatch)
    }
}
