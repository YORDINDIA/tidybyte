import Vision
import XCTest
@testable import Tidybyte

final class TaxonomyTableTests: XCTestCase {

    private var allIds: [String] {
        TaxonomyTable.categories.flatMap { $0.visionIds + $0.fallbackIds }
    }

    /// Every mapped id is a revision 2 identifier on the test device.
    func testEveryIdIsSupportedByRevision2() throws {
        let request = VNClassifyImageRequest()
        request.revision = VNClassifyImageRequestRevision2
        let supported = Set(try request.supportedIdentifiers())
        XCTAssertGreaterThan(supported.count, 1000)
        XCTAssertEqual(Set(allIds).subtracting(supported).sorted(), [])
    }

    func testNoIdBelongsToTwoCategories() {
        let counts = Dictionary(allIds.map { ($0, 1) }, uniquingKeysWith: +)
        let duplicates = counts.filter { $0.value > 1 }.keys.sorted()
        XCTAssertEqual(duplicates, [])
    }

    func testCategoryCountsMatchTheBrief() {
        XCTAssertEqual(TaxonomyTable.categories.count, 66)
        XCTAssertEqual(TaxonomyTable.categories.filter(\.isEnabled).count, 43)
    }

    func testOnlyReceiptsAndDocumentsAreIOS17Only() {
        let gated = TaxonomyTable.categories.filter { $0.flags.contains(.iOS17Only) }.map(\.key)
        XCTAssertEqual(Set(gated), ["receipts", "printed_text"])
    }

    func testEnabledCategoriesAreNeverUmbrellaSecondaryOnlyOrOptIn() {
        for category in TaxonomyTable.categories where category.isEnabled {
            XCTAssertFalse(category.flags.contains(.umbrella), category.key)
            XCTAssertFalse(category.flags.contains(.secondaryOnly), category.key)
            XCTAssertFalse(category.flags.contains(.optIn), category.key)
        }
    }

    func testExcludedLabelsAreNeverMapped() {
        for label in TaxonomyTable.excludedLabels {
            XCTAssertNil(TaxonomyTable.category(forVisionId: label), label)
            XCTAssertFalse(TaxonomyTable.isMappedLeaf(label), label)
        }
    }

    func testGenericLabelsAreExcludedAndFoodIsALeaf() {
        let generic = ["animal", "mammal", "bird", "sport", "recreation", "structure", "outdoor", "machine",
                       "consumer_electronics", "liquid", "ball", "people", "adult", "child", "teen", "baby", "feline"]
        for label in generic {
            XCTAssertTrue(TaxonomyTable.excludedLabels.contains(label), label)
        }
        XCTAssertEqual(TaxonomyTable.category(forVisionId: "food")?.key, "meals")
        XCTAssertTrue(TaxonomyTable.isMappedLeaf("food"))
    }

    func testDroppedIdsAreNotMapped() {
        for id in ["drink", "timepiece", "archery", "handwriting", "illustrations", "map"] {
            XCTAssertNil(TaxonomyTable.category(forVisionId: id), id)
        }
    }

    func testBallSportsIsTheOnlyFallback() {
        let fallbacks = TaxonomyTable.categories.filter { !$0.fallbackIds.isEmpty }
        XCTAssertEqual(fallbacks.map(\.key), ["ball_sports"])
        XCTAssertEqual(fallbacks.first?.visionIds, [])
        XCTAssertEqual(fallbacks.first?.fallbackIds, ["ball", "sport"])
    }

    func testPetsUseTheirOwnFloorAndMinimum() {
        let pets = TaxonomyTable.categories.first { $0.key == "pets" }
        XCTAssertEqual(pets?.floor, 0.50)
        XCTAssertEqual(pets?.minPhotos, 12)
        XCTAssertEqual(pets?.kind, .pet)
    }
}
