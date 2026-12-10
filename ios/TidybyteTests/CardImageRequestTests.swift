import XCTest
@testable import Tidybyte

final class CardImageRequestTests: XCTestCase {

    @MainActor
    func testOnlyLatestQueuedCardCanLoadAndPublishWhileMounted() async {
        enum Departure: CaseIterable { case stays, beforeStart, duringFetch }
        let initial = CGSize(width: 80, height: 100)
        let resized = CGSize(width: 93, height: 150)
        for count in 1...6 {
            for departure in Departure.allCases {
                for resize in [false, true] {
                    let started = AsyncStream<Void>.makeStream()
                    let releases = (0..<count).map { _ in AsyncStream<Void>.makeStream() }
                    var entered: [Int] = []
                    var shown: [Int] = []
                    var targets: [CGSize] = []
                    var tasks: [Task<Void, Never>] = []
                    for id in 1...count {
                        let task = CardImageLoad.replacing(tasks.last) {
                            entered.append(id)
                            await CardImageLoad.run(target: initial, fetch: { target in
                                targets.append(target)
                                started.continuation.yield()
                                for await _ in releases[id - 1].stream { break }
                                return id
                            }, currentTarget: { resize ? resized : initial }) { image, _ in
                                if let image { shown.append(image) }
                            }
                        }
                        tasks.append(task)
                    }
                    if departure == .beforeStart {
                        tasks.last?.cancel()
                    } else {
                        var iterator = started.stream.makeAsyncIterator()
                        _ = await iterator.next()
                        if departure == .duringFetch { tasks.last?.cancel() }
                    }
                    for release in releases { release.continuation.finish() }
                    for task in tasks { await task.value }
                    started.continuation.finish()
                    XCTAssertEqual(entered, departure == .beforeStart ? [] : [count])
                    let expected = departure == .beforeStart ? [] : (departure == .stays && resize ? [initial, resized] : [initial])
                    XCTAssertEqual(targets, expected)
                    XCTAssertEqual(shown, departure == .stays ? Array(repeating: count, count: expected.count) : [])
                }
            }
        }
    }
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
