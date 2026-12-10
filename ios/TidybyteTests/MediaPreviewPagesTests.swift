import XCTest
@testable import Tidybyte

@MainActor
final class MediaPreviewPagesTests: XCTestCase {
    func testPagesPairEveryAssetWithItsIndexInOrder() {
        let assets = ["a", "b", "c", "d"].map { makeTestAsset(id: $0) }
        let pages = PreviewPage.pages(of: assets)
        XCTAssertEqual(pages.count, 4)
        XCTAssertEqual(pages.map(\.index), [0, 1, 2, 3])
        XCTAssertEqual(pages.map(\.asset.id), ["a", "b", "c", "d"])
        // The same pairs the old `Array(assets.enumerated())` produced.
        for (page, pair) in zip(pages, assets.enumerated()) {
            XCTAssertEqual(page.index, pair.offset)
            XCTAssertEqual(page.asset, pair.element)
        }
        XCTAssertEqual(PreviewPage.pages(of: []).count, 0)
    }

    func testItemAtIndexIsNilOutsideTheList() {
        let assets = ["a", "b"].map { makeTestAsset(id: $0) }
        XCTAssertNil(MediaPreviewView.item(at: -1, in: assets))
        XCTAssertEqual(MediaPreviewView.item(at: 0, in: assets)?.id, "a")
        XCTAssertEqual(MediaPreviewView.item(at: 1, in: assets)?.id, "b")
        XCTAssertNil(MediaPreviewView.item(at: 2, in: assets))
        XCTAssertNil(MediaPreviewView.item(at: 0, in: []))
    }
}
