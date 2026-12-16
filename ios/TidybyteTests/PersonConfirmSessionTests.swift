import CoreGraphics
import XCTest
@testable import Tidybyte

/// Confirm-loop rules and the album candidate. Faces are synthetic: no personal photo is used.
final class PersonConfirmSessionTests: XCTestCase {
    private func face(_ n: Int, asset: String? = nil, day: Double = 0) -> FaceItem {
        FaceItem(key: "f\(n)", assetId: asset ?? "p\(n)", box: CGRect(x: 0.1, y: 0.1, width: 0.2, height: 0.2),
                 quality: 0.9, creationDate: Date(timeIntervalSince1970: day))
    }

    private func faces(_ range: Range<Int>) -> [FaceItem] {
        range.map { face($0, day: Double($0)) }
    }

    private func session() -> PersonConfirmSession {
        PersonConfirmSession(seed: [face(-1)])
    }

    private func markWrong(_ range: Range<Int>, in session: inout PersonConfirmSession) {
        for n in range { session.toggleWrong("f\(n)") }
    }

    func testFirstPagePassesAtTwelveOfTwentyFour() {
        var session = session()
        session.showPage(from: faces(0..<24))
        XCTAssertEqual(session.page.count, PersonConfirmSession.pageSize)
        markWrong(0..<12, in: &session)
        XCTAssertEqual(session.matchesOnPage, 12)

        session.commitPage()

        XCTAssertEqual(session.status, .confirming)
        XCTAssertTrue(session.canCreateAlbum)
    }

    func testFirstPageFailsAtElevenOfTwentyFour() {
        var session = session()
        session.showPage(from: faces(0..<24))
        markWrong(0..<13, in: &session)
        XCTAssertEqual(session.matchesOnPage, 11)

        session.commitPage()

        XCTAssertEqual(session.status, .notEnoughMatches)
        XCTAssertFalse(session.canCreateAlbum)
    }

    func testStopsWhenAPageHasFewerThanThreeMatches() {
        var session = session()
        session.showPage(from: faces(0..<24))
        session.commitPage()

        session.showPage(from: faces(24..<29))
        markWrong(24..<26, in: &session)
        XCTAssertEqual(session.matchesOnPage, 3)
        session.commitPage()
        XCTAssertEqual(session.status, .confirming, "three matches keep the loop going")

        session.showPage(from: faces(29..<34))
        markWrong(29..<32, in: &session)
        XCTAssertEqual(session.matchesOnPage, 2)
        session.commitPage()
        XCTAssertEqual(session.status, .noMoreMatches)
    }

    func testEmptyRankingShowsTheSeedFaceAndKeepsTheAlbumOption() {
        var session = session()
        session.showPage(from: [])
        XCTAssertEqual(session.page.map(\.key), ["f-1"], "the seed face is the first page, not confirmed unseen")
        XCTAssertTrue(session.confirmed.isEmpty)

        session.commitPage()

        XCTAssertEqual(session.status, .noMoreMatches)
        XCTAssertTrue(session.canCreateAlbum)
    }

    func testSeedFacesAreTheFirstPageAndConfirmedOnCommit() {
        var session = PersonConfirmSession(seed: [face(-1), face(-2)])
        session.showPage(from: faces(0..<3))

        XCTAssertEqual(session.page.map(\.key), ["f-1", "f-2", "f0", "f1", "f2"])
        XCTAssertTrue(session.confirmed.isEmpty, "nothing is confirmed before the page is committed")

        session.commitPage()

        XCTAssertTrue(session.confirmed.isSuperset(of: ["f-1", "f-2"]))
    }

    func testRejectedFacesAreNeverShownAgain() {
        var session = session()
        session.showPage(from: faces(0..<24))
        session.toggleWrong("f0")
        session.commitPage()
        XCTAssertTrue(session.rejected.contains("f0"))

        session.showPage(from: faces(0..<30))

        XCTAssertEqual(session.page.map(\.key), faces(23..<30).map(\.key))
    }

    func testRerankAfterConfirmSkipsConfirmedFaces() {
        var session = session()
        session.showPage(from: faces(0..<24))
        session.commitPage()

        session.showPage(from: faces(0..<30))

        XCTAssertEqual(session.page.map(\.key), faces(23..<30).map(\.key))
    }

    func testToggleOnlyMarksFacesOnTheCurrentPage() {
        var session = session()
        session.showPage(from: faces(0..<3))
        session.toggleWrong("unknown")
        XCTAssertEqual(session.markedWrong, [])

        session.toggleWrong("f1")
        XCTAssertEqual(session.markedWrong, ["f1"])
        session.toggleWrong("f1")
        XCTAssertEqual(session.markedWrong, [])
    }

    func testCandidateIsNewestFirstAndUniqueByPhoto() {
        let id = UUID()
        let confirmed = [
            face(1, asset: "p1", day: 10),
            face(2, asset: "p2", day: 30),
            face(3, asset: "p1", day: 10),
            face(4, asset: "p3", day: 20)
        ]

        let candidate = PersonAlbum.candidate(id: id, name: "  Sam  ", confirmed: confirmed)

        XCTAssertEqual(candidate?.kind, .person)
        XCTAssertEqual(candidate?.key, "person.\(id.uuidString)")
        XCTAssertEqual(candidate?.title, "Sam")
        XCTAssertEqual(candidate?.assetIds, ["p2", "p3", "p1"])
        XCTAssertEqual(candidate?.facts.isLessCertain, true)
        XCTAssertEqual(candidate?.facts.firstDate, Date(timeIntervalSince1970: 10))
        XCTAssertEqual(candidate?.facts.lastDate, Date(timeIntervalSince1970: 30))
    }

    func testNoCandidateWithoutNameOrConfirmedFaces() {
        XCTAssertNil(PersonAlbum.candidate(id: UUID(), name: "   ", confirmed: [face(1)]))
        XCTAssertNil(PersonAlbum.candidate(id: UUID(), name: "Sam", confirmed: []))
    }

    func testCreateAlbumIsOfferedOnlyAfterPageOnePasses() {
        var session = session()
        session.showPage(from: faces(0..<24))
        XCTAssertFalse(session.canCreateAlbum, "no page is committed yet")

        session.commitPage()

        XCTAssertEqual(session.status, .confirming)
        XCTAssertTrue(session.canCreateAlbum)
    }

    @MainActor
    func testAlbumAfterPageOneHoldsOnlyConfirmedPhotos() async {
        // Page 1 is the seed f-1 and f0...f22. It rejects f0...f11, so the album holds f-1 and f12...f22.
        let model = PersonConfirmModel(seed: [face(-1)], service: StubPeopleService(faces: faces(0..<48)))
        model.name = "Sam"
        await model.loadIfNeeded()
        for n in 0..<12 { model.toggleWrong("f\(n)") }

        await model.next()

        XCTAssertEqual(model.session.status, .confirming)
        XCTAssertTrue(model.canCreateAlbum)
        XCTAssertEqual(Set(model.albumCandidate()?.assetIds ?? []), Set(["p-1"] + (12..<23).map { "p\($0)" }))
    }
}

/// Ranks every face that is not yet confirmed, so a second page exists.
private struct StubPeopleService: PeopleServing {
    let faces: [FaceItem]

    func status() async -> PeopleStatus { PeopleStatus(photosScanned: 0, faces: faces.count) }
    func scan(progress: @escaping @Sendable (Double) -> Void) async throws -> PeopleScanner.Summary { PeopleScanner.Summary() }
    func allFaces() async -> [FaceItem] { faces }
    func seedGroups() async throws -> [PeopleSeedGroup] { [] }
    func rank(confirmed: [FaceItem]) async throws -> [FaceItem] {
        let done = Set(confirmed.map(\.key))
        return faces.filter { !done.contains($0.key) }
    }
    func savedPerson(overlapping keys: [String]) async -> FaceStore.PersonRecord? { nil }
    func suggestions() async throws -> [PeopleSuggestion] { [] }
    func savePerson(_ person: FaceStore.PersonRecord) async throws {}
    func deleteAllFaceData() async {}
}
