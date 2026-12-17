import XCTest
@testable import Tidybyte

/// Stands in for the on-device model. The real model never runs in tests.
actor FakeAlbumTitleGenerator: AlbumTitleGenerating {
    nonisolated let modelVersion: String
    private let isAvailable: Bool
    private let respond: @Sendable (AlbumTitleBrief) async throws -> String
    private(set) var calls = 0

    init(available: Bool = true, modelVersion: String = "fake-1",
         respond: @escaping @Sendable (AlbumTitleBrief) async throws -> String = { "Album \($0.photoCount)" }) {
        self.isAvailable = available
        self.modelVersion = modelVersion
        self.respond = respond
    }

    func canGenerate(in language: AppLanguage) async -> Bool { isAvailable }

    func title(for brief: AlbumTitleBrief, in language: AppLanguage) async throws -> String {
        calls += 1
        return try await respond(brief)
    }
}

final class AlbumTitleSuggesterTests: XCTestCase {
    private var directory: URL!
    private var cacheURL: URL { directory.appending(path: "titles.json") }

    override func setUp() {
        super.setUp()
        directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: directory)
        super.tearDown()
    }

    private var parisFacts: OrganizeFacts {
        OrganizeFacts(placeName: "Paris",
                      firstDate: LocalDay.noon(PlaceTestFixtures.day(2024, 5, 10)),
                      lastDate: LocalDay.noon(PlaceTestFixtures.day(2024, 5, 15)))
    }

    /// A candidate whose template is "Paris, May 10–15, 2024" unless `title` says otherwise.
    private func candidate(_ kind: OrganizeKind = .trip, key: String = "trip.paris",
                           title: String = "Paris, May 10–15, 2024", facts: OrganizeFacts? = nil,
                           count: Int = 3) -> OrganizeCandidate {
        OrganizeCandidate(kind: kind, key: key, title: title,
                          assetIds: (0..<count).map { "\(key)-\($0)" },
                          facts: facts ?? parisFacts)
    }

    private func suggest(_ suggester: AlbumTitleSuggester, _ candidates: [OrganizeCandidate],
                         existing: [String] = []) async -> [String] {
        await suggester.suggest(for: candidates, existingTitles: existing).map(\.title)
    }

    // MARK: - Fallback

    func testUnavailableModelKeepsEveryTemplate() async {
        let fake = FakeAlbumTitleGenerator(available: false) { _ in "Paris in May 2024" }
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english),
                                   [candidate(), candidate(.event, key: "event.b", title: "Birthday, May 15, 2024")])
        XCTAssertEqual(titles, ["Paris, May 10–15, 2024", "Birthday, May 15, 2024"])
        let calls = await fake.calls
        XCTAssertEqual(calls, 0)
    }

    func testValidModelTitleReplacesTheTemplate() async {
        let fake = FakeAlbumTitleGenerator { _ in "Paris in May 2024" }
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english), [candidate()])
        XCTAssertEqual(titles, ["Paris in May 2024"])
    }

    func testRejectedModelTitleKeepsTheTemplate() async {
        let fake = FakeAlbumTitleGenerator { _ in "Lyon in May 2024" }
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english), [candidate()])
        XCTAssertEqual(titles, ["Paris, May 10–15, 2024"])
    }

    func testModelFailureKeepsTheTemplate() async {
        let fake = FakeAlbumTitleGenerator { _ in throw AlbumTitleError.unavailable }
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english), [candidate()])
        XCTAssertEqual(titles, ["Paris, May 10–15, 2024"])
    }

    func testSlowModelIsAbandonedAtTheTimeBudget() async {
        let fake = FakeAlbumTitleGenerator { _ in
            try await Task.sleep(for: .seconds(10))
            return "Paris in May 2024"
        }
        let suggester = AlbumTitleSuggester(generator: fake, language: .english, timeBudget: .milliseconds(100))
        let start = ContinuousClock.now
        let titles = await suggest(suggester, [candidate()])
        XCTAssertEqual(titles, ["Paris, May 10–15, 2024"])
        XCTAssertLessThan(ContinuousClock.now - start, .seconds(5))
    }

    // MARK: - Scope

    func testExcludedKindsNeverReachTheModel() async {
        let fake = FakeAlbumTitleGenerator { _ in "Paris in May 2024" }
        let input = [candidate(.person, key: "person.a", title: "Mum"),
                     candidate(.category, key: "category.food", title: "Food"),
                     candidate(.document, key: "document.receipts", title: "Receipts"),
                     candidate(.screenshots, key: "screenshots.code", title: "Code")]
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english), input)
        XCTAssertEqual(titles, ["Mum", "Food", "Receipts", "Code"])
        let calls = await fake.calls
        XCTAssertEqual(calls, 0)
    }

    // MARK: - Duplicates

    func testTitleMatchingAnExistingAlbumIsRejected() async {
        let fake = FakeAlbumTitleGenerator { _ in "paris in may 2024" }
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english),
                                   [candidate()], existing: ["Paris in May 2024"])
        XCTAssertEqual(titles, ["Paris, May 10–15, 2024"])
    }

    func testTitleMatchingAnotherProposalIsRejected() async {
        let fake = FakeAlbumTitleGenerator { _ in "Paris in May 2024" }
        let trip = candidate()
        let dogs = candidate(.thing, key: "thing.dogs", title: "Dogs", facts: OrganizeFacts())
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english), [trip, dogs])
        XCTAssertEqual(titles, ["Paris in May 2024", "Dogs"])
    }

    // MARK: - Budget

    func testModelCallsStopAtTwelvePerRun() async {
        let fake = FakeAlbumTitleGenerator { brief in "Group \(brief.photoCount)" }
        let input = (1...20).map { index in
            candidate(.thing, key: "thing.\(index)", title: "Template \(index)", facts: OrganizeFacts(), count: index)
        }
        let titles = await suggest(AlbumTitleSuggester(generator: fake, language: .english), input)
        let calls = await fake.calls
        XCTAssertEqual(calls, AlbumTitleSuggester.maxModelCalls)
        XCTAssertEqual(AlbumTitleSuggester.maxModelCalls, 12)
        XCTAssertEqual(Array(titles.prefix(12)), (1...12).map { "Group \($0)" })
        XCTAssertEqual(Array(titles.suffix(8)), (13...20).map { "Template \($0)" })
    }

    // MARK: - Cache

    func testCachedTitleAvoidsAModelCall() async {
        let first = FakeAlbumTitleGenerator { _ in "Paris in May 2024" }
        _ = await suggest(AlbumTitleSuggester(generator: first, language: .english, cacheURL: cacheURL), [candidate()])
        let firstCalls = await first.calls
        XCTAssertEqual(firstCalls, 1)

        let second = FakeAlbumTitleGenerator { _ in "Something else in May 2024" }
        let titles = await suggest(AlbumTitleSuggester(generator: second, language: .english, cacheURL: cacheURL), [candidate()])
        let secondCalls = await second.calls
        XCTAssertEqual(secondCalls, 0)
        XCTAssertEqual(titles, ["Paris in May 2024"])
    }

    func testCacheIsDiscardedWhenTheModelVersionChanges() async {
        let old = FakeAlbumTitleGenerator(modelVersion: "v1") { _ in "Paris in May 2024" }
        _ = await suggest(AlbumTitleSuggester(generator: old, language: .english, cacheURL: cacheURL), [candidate()])

        let new = FakeAlbumTitleGenerator(modelVersion: "v2") { _ in "Paris in May 2024" }
        _ = await suggest(AlbumTitleSuggester(generator: new, language: .english, cacheURL: cacheURL), [candidate()])
        let newCalls = await new.calls
        XCTAssertEqual(newCalls, 1)
    }

    func testCacheKeyChangesWithLanguageAndLargeCountChangesOnly() {
        let base = AlbumTitleSuggester.factsKey(candidate(count: 40), language: .english)
        XCTAssertEqual(base, AlbumTitleSuggester.factsKey(candidate(count: 41), language: .english))
        XCTAssertNotEqual(base, AlbumTitleSuggester.factsKey(candidate(count: 100), language: .english))
        XCTAssertNotEqual(base, AlbumTitleSuggester.factsKey(candidate(count: 40), language: .german))
    }

    // MARK: - Inputs

    func testBriefUsesPlainLabelsCountAndSpan() {
        let facts = OrganizeFacts(firstDate: LocalDay.noon(PlaceTestFixtures.day(2024, 5, 10)),
                                  lastDate: LocalDay.noon(PlaceTestFixtures.day(2024, 5, 15)),
                                  topLabels: ["birthday_cake", "dog", "tree", "sky"])
        let brief = AlbumTitleSuggester.brief(for: candidate(.event, facts: facts, count: 7), language: .english)
        XCTAssertEqual(brief.labels, ["birthday cake", "dog", "tree"])
        XCTAssertEqual(brief.photoCount, 7)
        XCTAssertEqual(brief.kind, .event)
        XCTAssertTrue(brief.dateSpan?.contains("2024") == true)
    }

    func testEffectiveLanguageUsesTheInAppOverrideFirst() {
        XCTAssertEqual(AppLanguage.effective(choice: .german, preferred: ["fr-FR"]), .german)
        XCTAssertEqual(AppLanguage.effective(choice: nil, preferred: ["fr-FR", "en-US"]), .french)
        XCTAssertEqual(AppLanguage.effective(choice: nil, preferred: ["xx-YY"]), .english)
        XCTAssertEqual(AppLanguage.effective(choice: .system, preferred: ["ja-JP"]), .japanese)
    }
}
