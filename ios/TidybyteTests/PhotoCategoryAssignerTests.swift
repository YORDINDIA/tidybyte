import XCTest
@testable import Tidybyte

final class PhotoCategoryAssignerTests: XCTestCase {

    private func assign(_ scores: [String: Float], screenshot: Bool = false,
                        osMajor: Int = 18,
                        categories: [TaxonomyCategory] = TaxonomyTable.categories) -> CategoryAssignment {
        PhotoCategoryAssigner(osMajorVersion: osMajor)
            .assign(scores: scores, isScreenshot: screenshot, categories: categories)
    }

    private func custom(_ key: String, ids: [String], flags: TaxonomyFlags) -> TaxonomyCategory {
        TaxonomyCategory(key: key, kind: .thing, title: key, visionIds: ids, flags: flags)
    }

    // MARK: - Primary and secondary

    func testPrimaryIsTheHighestScoreAndSecondaryFollows() {
        let result = assign(["meals": 0.9, "desserts": 0.7, "drinks": 0.5])
        XCTAssertEqual(result, CategoryAssignment(primary: "meals", secondary: "desserts"))
    }

    func testSecondaryNeedsSixtyPercent() {
        XCTAssertNil(assign(["meals": 0.9, "desserts": 0.59]).secondary)
        XCTAssertEqual(assign(["meals": 0.9, "desserts": 0.60]).secondary, "desserts")
    }

    func testAtMostOneSecondaryIsKept() {
        let result = assign(["meals": 0.9, "desserts": 0.8, "drinks": 0.7])
        XCTAssertEqual(result.primary, "meals")
        XCTAssertEqual(result.secondary, "desserts")
    }

    func testNoScoresGivesNoCategory() {
        XCTAssertEqual(assign([:]), .none)
    }

    // MARK: - Umbrella and secondary-only

    func testUmbrellaNeverBecomesPrimary() {
        let categories = [custom("broad", ids: ["broad_label"], flags: [.v1, .umbrella]),
                          TaxonomyTable.categories.first { $0.key == "flowers" }!]
        let result = assign(["broad": 0.99, "flowers": 0.3], categories: categories)
        XCTAssertEqual(result, CategoryAssignment(primary: "flowers", secondary: nil))
    }

    func testUmbrellaNeverBecomesSecondary() {
        let categories = [custom("broad", ids: ["broad_label"], flags: [.v1, .umbrella]),
                          TaxonomyTable.categories.first { $0.key == "flowers" }!]
        let result = assign(["flowers": 0.9, "broad": 0.8], categories: categories)
        XCTAssertEqual(result, CategoryAssignment(primary: "flowers", secondary: nil))
    }

    func testSecondaryOnlyNeverAssigned() {
        XCTAssertEqual(assign(["sky_secondary": 0.99]), .none)
    }

    func testOptInNeverAssigned() {
        let categories = [custom("tickets", ids: ["ticket"], flags: [.v1, .optIn])]
        XCTAssertEqual(assign(["tickets": 0.9], categories: categories), .none)
    }

    func testDisabledCategoryNeverAssigned() {
        XCTAssertEqual(assign(["vehicles_planes": 0.9]), .none)
    }

    // MARK: - Screenshots

    func testScreenshotsNeverGetLabelCategories() {
        XCTAssertEqual(assign(["meals": 0.99, "desserts": 0.9], screenshot: true), .none)
    }

    // MARK: - OS gating

    func testIOS17OnlyCategoriesNeedIOSBelow18() {
        XCTAssertEqual(assign(["receipts": 0.9], osMajor: 17).primary, "receipts")
        XCTAssertEqual(assign(["receipts": 0.9], osMajor: 18), .none)
        XCTAssertEqual(assign(["printed_text": 0.9], osMajor: 17).primary, "printed_text")
        XCTAssertEqual(assign(["printed_text": 0.9], osMajor: 18), .none)
    }

    func testGatedCategoryFallsBackToAnEligibleOne() {
        let result = assign(["receipts": 0.9, "meals": 0.7], osMajor: 18)
        XCTAssertEqual(result, CategoryAssignment(primary: "meals", secondary: nil))
    }

    // MARK: - Tie-breaks

    /// The tie goes to the category with fewer ids. The tied one is not a secondary.
    func testTieGoesToTheCategoryWithFewerIds() {
        // sport_soccer has 1 id, sport_golf has 5.
        let result = assign(["sport_golf": 0.8, "sport_soccer": 0.8])
        XCTAssertEqual(result, CategoryAssignment(primary: "sport_soccer", secondary: nil))
    }

    func testTieOnIdCountGoesToTheLowerKey() {
        // sport_basketball and sport_soccer each have 1 id.
        let result = assign(["sport_soccer": 0.8, "sport_basketball": 0.8])
        XCTAssertEqual(result.primary, "sport_basketball")
    }

    // MARK: - Ancestor ties (Vision copies a child's confidence to its parent)

    private struct Label: LabelObservation {
        let identifier: String
        let confidence: Float
        var hasPrecisionRecallCurve: Bool { false }
        func hasMinimumPrecision(_ precision: Float, forRecall recall: Float) -> Bool { false }
    }

    private func gated(_ labels: [(String, Float)]) -> [String: Float] {
        LabelGate.scores(for: labels.map { Label(identifier: $0.0, confidence: $0.1) })
    }

    func testDessertPhotoIsDessertsOnly() {
        let scores = gated([("cake", 0.9), ("food", 0.9)])
        XCTAssertEqual(assign(scores), CategoryAssignment(primary: "desserts", secondary: nil))
    }

    func testLionPhotoIsWildAnimalsOnlyWithoutPets() {
        let scores = gated([("lion", 0.9), ("feline", 0.9)])
        XCTAssertNil(scores["pets"])
        XCTAssertEqual(assign(scores), CategoryAssignment(primary: "wild_mammals", secondary: nil))
    }

    /// A second subject with its own confidence keeps its secondary.
    func testTwoSubjectPhotoKeepsItsSecondary() {
        let scores = gated([("dog", 0.9), ("beach", 0.7)])
        XCTAssertEqual(assign(scores), CategoryAssignment(primary: "pets", secondary: "beaches_coast"))
    }

    func testTieToleranceIsOneThousandth() {
        XCTAssertNil(assign(["desserts": 0.9009, "meals": 0.9]).secondary)
        XCTAssertEqual(assign(["desserts": 0.902, "meals": 0.9]).secondary, "meals")
    }

    /// A tied candidate is skipped, and a lower candidate above 0.60 can still be the secondary.
    func testTiedSecondaryDoesNotBlockALowerOne() {
        XCTAssertEqual(assign(["meals": 0.9, "desserts": 0.9, "drinks": 0.7]),
                       CategoryAssignment(primary: "desserts", secondary: "drinks"))
    }
}
