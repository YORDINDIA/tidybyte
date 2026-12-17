import XCTest
@testable import Tidybyte

final class CategoryCandidatesTests: XCTestCase {
    private func photo(_ id: String, _ categories: Set<PhotoCategory>, daysAgo: Double = 1) -> CategorizedPhoto {
        let asset = AssetSummary(
            id: id, mediaType: .photo,
            creationDate: Date(timeIntervalSinceReferenceDate: 800_000_000 - daysAgo * 86_400),
            modificationDate: nil, pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
        return CategorizedPhoto(id: id, asset: asset, categories: categories)
    }

    func testOnlySelectedNonEmptyCategoriesBecomeCandidatesInCategoryOrder() {
        let photos = [
            photo("a", [.food]),
            photo("b", [.pets]),
        ]
        let candidates = CategoryCandidates.make(photos: photos, selected: [.pets, .food, .nature])
        XCTAssertEqual(candidates.map(\.key), ["smartCategory.food", "smartCategory.pets"])
        XCTAssertEqual(candidates.map(\.title), [PhotoCategory.food.title, PhotoCategory.pets.title])
        XCTAssertTrue(candidates.allSatisfy { $0.kind == .category })
    }

    func testMultiCategoryPhotoAppearsInEachSelectedCategory() {
        let photos = [photo("a", [.food, .documents])]
        let candidates = CategoryCandidates.make(photos: photos, selected: [.food, .documents])
        XCTAssertEqual(candidates.map(\.assetIds), [["a"], ["a"]])
    }

    func testMembersAreNewestFirstWithoutDuplicates() {
        let photos = [
            photo("old", [.food], daysAgo: 30),
            photo("new", [.food], daysAgo: 1),
            photo("mid", [.food], daysAgo: 10),
            photo("new", [.food], daysAgo: 1),
        ]
        let candidate = CategoryCandidates.make(photos: photos, selected: [.food]).first
        XCTAssertEqual(candidate?.assetIds, ["new", "mid", "old"])
        XCTAssertEqual(candidate?.facts.lastDate, photos[1].asset.creationDate)
        XCTAssertEqual(candidate?.facts.firstDate, photos[0].asset.creationDate)
    }

    func testEmptySelectionAndEmptyCategoriesProduceNothing() {
        let photos = [photo("a", [.food])]
        XCTAssertTrue(CategoryCandidates.make(photos: photos, selected: []).isEmpty)
        XCTAssertTrue(CategoryCandidates.make(photos: photos, selected: [.memes]).isEmpty)
    }
}
