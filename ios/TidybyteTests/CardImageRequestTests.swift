import XCTest
@testable import Tidybyte

final class CardImageRequestTests: XCTestCase {
    /// The deck and first-layout frame can arrive in either order. Fold/unfold
    /// and partially measured frames still produce a usable decode on each axis.
    func testRequestSizeAcrossFrameAndDisplayChanges() {
        let sizes = [CGSize.zero, CGSize(width: 0, height: 8), CGSize(width: 8, height: 0),
                     CGSize(width: 10, height: 10), CGSize(width: 390, height: 700),
                     CGSize(width: 466, height: 678), CGSize(width: 669, height: 951)]
        for deck in sizes {
            for frame in sizes {
                for scale: CGFloat in [1, 2, 3] {
                    let pixels = CardImageRequest.size(deckTarget: deck, frame: frame, displayScale: scale)
                    let width = deck == .zero ? frame.width * scale : deck.width
                    let height = deck == .zero ? frame.height * scale : deck.height
                    XCTAssertEqual(pixels.width, max(64, width))
                    XCTAssertEqual(pixels.height, max(64, height))
                }
            }
        }
    }

    /// The two geometry observers can disagree on either axis. Exactly half a
    /// pixel of noise is tolerated. An in-flight or first load owns its request.
    func testReloadTracksBothAxesAndImageState() {
        let prior = CGSize(width: 1170, height: 2100)
        let deltas: [CGFloat] = [-700, -0.75, -0.5, 0, 0.5, 0.75, 700]
        for hasImage in [false, true] {
            for loading in [false, true] {
                XCTAssertFalse(CardImageRequest.shouldReload(currentTarget: .zero, lastRequestedTarget: prior,
                                                             hasImage: hasImage, isLoading: loading))
                for x in deltas {
                    for y in deltas {
                        let current = CGSize(width: prior.width + x, height: prior.height + y)
                        let reload = CardImageRequest.shouldReload(currentTarget: current, lastRequestedTarget: prior,
                                                                   hasImage: hasImage, isLoading: loading)
                        XCTAssertEqual(reload, hasImage && !loading && max(abs(x), abs(y)) > 0.5)
                    }
                }
            }
        }
    }
}
