import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class SmartCategoryAlbumSheetTests: XCTestCase {
    private let older = Date(timeIntervalSince1970: 1_600_000_000)
    private let newer = Date(timeIntervalSince1970: 1_700_000_000)

    private func photo(_ id: String, _ categories: Set<PhotoCategory>, created: Date? = nil) -> CategorizedPhoto {
        CategorizedPhoto(id: id, asset: OrganizeFixtures.asset(id, created: created ?? newer), categories: categories)
    }

    func testDefaultSelectionChecksOnlyNonEmptyDefaultCategories() {
        let nonEmpty: [PhotoCategory] = [.memes, .documents, .food, .selfies]
        XCTAssertEqual(SmartCategoryAlbumSheet.defaultSelection(for: nonEmpty), [.documents, .food])
    }

    func testCountsAndNonEmptyFollowCategoryOrder() {
        let photos = [photo("a", [.food, .pets]), photo("b", [.food]), photo("c", [.memes])]
        let counts = SmartCategoryAlbumSheet.counts(of: photos)
        XCTAssertEqual(counts[.food], 2)
        XCTAssertEqual(counts[.pets], 1)
        XCTAssertNil(counts[.documents])
        XCTAssertEqual(SmartCategoryAlbumSheet.nonEmpty(counts), [.memes, .food, .pets])
    }

    func testPartialNoteAppearsOnlyForPartialScans() {
        XCTAssertNil(SmartCategoryAlbumSheet.partialNote(isPartial: false, scanned: 120, total: 4_000))
        let note = SmartCategoryAlbumSheet.partialNote(isPartial: true, scanned: 12, total: 999)
        XCTAssertTrue(note?.contains("12") ?? false)
        XCTAssertTrue(note?.contains("999") ?? false)
    }

    func testCandidatesAreNewestFirstAndDeduplicated() {
        let photos = [
            photo("a", [.food], created: older),
            photo("a", [.food], created: older),
            photo("b", [.food, .pets], created: newer),
            photo("c", [.pets], created: older.addingTimeInterval(10))
        ]
        let candidates = SmartCategoryAlbumSheet.candidates(photos: photos, selected: [.food, .pets])

        XCTAssertEqual(candidates.map(\.key), ["smartCategory.food", "smartCategory.pets"])
        XCTAssertEqual(candidates.map(\.title), ["Food", "Pets"])
        XCTAssertEqual(candidates[0].assetIds, ["b", "a"])
        XCTAssertEqual(candidates[1].assetIds, ["b", "c"])
        XCTAssertEqual(candidates[0].facts.firstDate, older)
        XCTAssertEqual(candidates[0].facts.lastDate, newer)
        XCTAssertTrue(candidates.allSatisfy { $0.kind == .category && !$0.facts.isLessCertain })
    }

    func testCandidatesSkipUnselectedCategories() {
        let photos = [photo("a", [.food]), photo("b", [.nature])]
        let candidates = SmartCategoryAlbumSheet.candidates(photos: photos, selected: [.nature])
        XCTAssertEqual(candidates.map(\.key), ["smartCategory.nature"])
    }

    func testCreateAlbumsMenuStateHidesWithoutCategoriesAccessOrWhileBusy() {
        XCTAssertEqual(SmartCategoriesView.albumMenuState(hasCategories: false, canTrustLibrary: true, isBusy: false, hasAlbums: false), .hidden)
        XCTAssertEqual(SmartCategoriesView.albumMenuState(hasCategories: true, canTrustLibrary: false, isBusy: false, hasAlbums: false), .hidden)
        XCTAssertEqual(SmartCategoriesView.albumMenuState(hasCategories: true, canTrustLibrary: true, isBusy: true, hasAlbums: false), .hidden)
    }

    func testCreateAlbumsMenuStateReadsUpdateOnceTidyByteHasAlbums() {
        XCTAssertEqual(SmartCategoriesView.albumMenuState(hasCategories: true, canTrustLibrary: true, isBusy: false, hasAlbums: false), .create)
        XCTAssertEqual(SmartCategoriesView.albumMenuState(hasCategories: true, canTrustLibrary: true, isBusy: false, hasAlbums: true), .update)
    }

    func testProposalInputsMatchTheSelectedCategoriesAndKeepTheSummaries() {
        let photos = [photo("a", [.food]), photo("b", [.nature])]
        let inputs = SmartCategoryAlbumSheet.proposalInputs(photos: photos, selected: [.food])
        XCTAssertEqual(inputs.candidates.map(\.key), ["smartCategory.food"])
        XCTAssertNotNil(inputs.summaries["a"])
    }

    func testCreateAlbumsMenuSymbolExists() {
        XCTAssertNotNil(UIImage(systemName: "rectangle.stack.badge.plus"))
    }
}
