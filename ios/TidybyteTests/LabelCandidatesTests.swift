import XCTest
@testable import Tidybyte

final class LabelCandidatesTests: XCTestCase {

    private func photo(_ id: String, day: Int, primary: String? = nil, secondary: String? = nil,
                       labels: [String] = [], topic: ScreenshotTopic? = nil) -> LabelCandidatePhoto {
        LabelCandidatePhoto(
            id: id,
            createdAt: Date(timeIntervalSince1970: TimeInterval(day * 86_400)),
            assignment: CategoryAssignment(primary: primary, secondary: secondary),
            labelIds: labels,
            screenshotTopic: topic
        )
    }

    private func meals(count: Int) -> [LabelCandidatePhoto] {
        (0..<count).map { photo("m\($0)", day: $0, primary: "meals") }
    }

    private func candidate(_ key: String, in candidates: [OrganizeCandidate]) -> OrganizeCandidate? {
        candidates.first { $0.key == key }
    }

    // MARK: - Threshold

    func testCategoryNeedsItsMinimumPhotos() {
        XCTAssertNil(candidate("label.meals", in: LabelCandidates.make(meals(count: 9))))
        XCTAssertNotNil(candidate("label.meals", in: LabelCandidates.make(meals(count: 10))))
    }

    func testPetsNeedTwelvePhotos() {
        let pets = { (count: Int) in (0..<count).map { self.photo("p\($0)", day: $0, primary: "pets") } }
        XCTAssertNil(candidate("label.pets", in: LabelCandidates.make(pets(11))))
        XCTAssertNotNil(candidate("label.pets", in: LabelCandidates.make(pets(12))))
    }

    /// A secondary assignment counts toward its category.
    func testSecondaryAssignmentCountsTowardBothCategories() {
        let photos = (0..<10).map { photo("x\($0)", day: $0, primary: "meals", secondary: "desserts") }
        let candidates = LabelCandidates.make(photos)
        XCTAssertEqual(candidate("label.meals", in: candidates)?.assetIds.count, 10)
        XCTAssertEqual(candidate("label.desserts", in: candidates)?.assetIds.count, 10)
    }

    // MARK: - Keys, kind and title

    func testLabelCandidateKeyKindAndTitle() {
        let candidates = LabelCandidates.make(meals(count: 10))
        let food = candidate("label.meals", in: candidates)
        XCTAssertEqual(food?.kind, .thing)
        XCTAssertEqual(food?.title, L10n.string("Food"))
    }

    func testPetsCandidateIsAPetAlbum() {
        let pets = (0..<12).map { photo("p\($0)", day: $0, primary: "pets") }
        XCTAssertEqual(candidate("label.pets", in: LabelCandidates.make(pets))?.kind, .pet)
    }

    // MARK: - Order and facts

    func testIdsAreNewestFirst() {
        let photos = [photo("old", day: 1, primary: "meals")]
            + (2..<11).map { photo("d\($0)", day: $0, primary: "meals") }
            + [photo("new", day: 50, primary: "meals")]
        let ids = candidate("label.meals", in: LabelCandidates.make(photos))?.assetIds
        XCTAssertEqual(ids?.first, "new")
        XCTAssertEqual(ids?.last, "old")
    }

    func testFirstAndLastDatesSpanTheMembers() {
        let photos = (0..<10).map { photo("m\($0)", day: $0 + 5, primary: "meals") }
        let facts = candidate("label.meals", in: LabelCandidates.make(photos))?.facts
        XCTAssertEqual(facts?.firstDate, Date(timeIntervalSince1970: 5 * 86_400))
        XCTAssertEqual(facts?.lastDate, Date(timeIntervalSince1970: 14 * 86_400))
    }

    func testTopLabelsAreTheThreeMostFrequentMappedIds() {
        var photos: [LabelCandidatePhoto] = []
        for index in 0..<10 {
            let labels = index < 5 ? ["pizza", "apple", "dog"] : ["pizza", "pasta"]
            photos.append(photo("m\(index)", day: index, primary: "meals", labels: labels))
        }
        let top = candidate("label.meals", in: LabelCandidates.make(photos))?.facts.topLabels
        // dog is not a meals id. apple and pasta tie at 5 and sort by name.
        XCTAssertEqual(top, ["pizza", "apple", "pasta"])
    }

    // MARK: - Screenshot topics

    func testCodeTopicCandidate() {
        let shots = (0..<10).map { photo("s\($0)", day: $0, topic: .code) }
        let found = candidate("screenshots.code", in: LabelCandidates.make(shots))
        XCTAssertEqual(found?.kind, .screenshots)
        XCTAssertEqual(found?.title, "Code Screenshots")
        XCTAssertEqual(found?.facts.isLessCertain, false)
    }

    func testShoppingTopicIsLessCertain() {
        let shots = (0..<10).map { photo("s\($0)", day: $0, topic: .shopping) }
        let found = candidate("screenshots.shopping", in: LabelCandidates.make(shots))
        XCTAssertEqual(found?.title, "Shopping Screenshots")
        XCTAssertEqual(found?.facts.isLessCertain, true)
    }

    func testScreenshotTopicNeedsTenPhotos() {
        let shots = (0..<9).map { photo("s\($0)", day: $0, topic: .code) }
        XCTAssertNil(candidate("screenshots.code", in: LabelCandidates.make(shots)))
    }

    // MARK: - Order of the result

    func testLargestFirstThenByKey() {
        let photos = meals(count: 12)
            + (0..<10).map { photo("d\($0)", day: $0, primary: "desserts") }
            + (0..<10).map { photo("c\($0)", day: $0, primary: "drinks") }
        XCTAssertEqual(LabelCandidates.make(photos).map(\.key), ["label.meals", "label.desserts", "label.drinks"])
    }
}
