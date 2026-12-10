import XCTest
@testable import Tidybyte

/// Live Photo swipe review (one batch, one iOS prompt) and the sort orders
/// shared by the Cleanup tools and the Swipe tab's Largest First deck.
@MainActor
final class LivePhotoReviewAndSortTests: XCTestCase {

    private func asset(
        _ id: String,
        size: Int64 = 0,
        taken: TimeInterval? = nil,
        duration: TimeInterval = 0,
        burst: String? = nil,
        filename: String? = nil
    ) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: duration > 0 ? .video : .photo,
            creationDate: taken.map { Date(timeIntervalSince1970: $0) },
            modificationDate: nil, pixelWidth: 100, pixelHeight: 100, duration: duration, fileSize: size,
            filename: filename, isFavorite: false, isBurst: burst != nil, burstIdentifier: burst,
            isLivePhoto: true, isScreenshot: false, isLocallyAvailable: true
        )
    }

    // MARK: - Review deck

    func testDeckStartsAtTheTappedPhotoAndWrapsAround() {
        let deck = LivePhotoReviewDeck(ids: ["a", "b", "c", "d"], startingAt: "c")
        XCTAssertEqual(deck.ids, ["c", "d", "a", "b"])
        XCTAssertEqual(deck.current, "c")
        XCTAssertEqual(LivePhotoReviewDeck(ids: ["a", "b"], startingAt: "gone").ids, ["a", "b"])
    }

    func testDecisionsUndoAndToggle() {
        var deck = LivePhotoReviewDeck(ids: ["a", "b", "c"])
        deck.decide(convert: true, shownIds: ["a", "b", "c"])
        deck.decide(convert: false, shownIds: [])
        XCTAssertEqual(deck.markedIds, ["a"])
        XCTAssertEqual(deck.current, "c")

        deck.undo()
        XCTAssertEqual(deck.current, "b")
        XCTAssertNil(deck.decisions["b"], "Undo forgets the decision it takes back")

        deck.decide(convert: true, shownIds: ["a", "b", "c"])
        deck.decide(convert: true, shownIds: ["a", "b", "c"])
        XCTAssertTrue(deck.isFinished)
        XCTAssertNil(deck.current)
        XCTAssertEqual(deck.markedIds, ["a", "b", "c"])

        deck.decide(convert: false, shownIds: []) // finished: no-op
        XCTAssertEqual(deck.markedIds, ["a", "b", "c"])

        deck.toggle("b")
        XCTAssertEqual(deck.markedIds, ["a", "c"], "Unchecking in the review leaves the photo a Live Photo")
        deck.toggle("b")
        XCTAssertEqual(deck.markedIds, ["a", "b", "c"])
        deck.toggle("never-decided")
        XCTAssertNil(deck.decisions["never-decided"])
    }

    func testUndoAtTheStartDoesNothing() {
        var deck = LivePhotoReviewDeck(ids: ["a"])
        deck.undo()
        XCTAssertEqual(deck.current, "a")
        XCTAssertFalse(deck.canUndo)
    }

    // MARK: - Batch scope

    func testEligibleIdsAreConvertibleRowsInListOrderNarrowedToTheReview() {
        var items = ["a", "b", "c", "d"].map { LivePhotoItem(id: $0, asset: asset($0)) }
        items[1].conversionState = .completed
        items[3].conversionState = .failed("x")

        XCTAssertEqual(LivePhotosConverterViewModel.eligibleIds(items: items, accepted: nil), ["a", "c", "d"],
                       "A failed row is retried: its Live Photo was never deleted")
        XCTAssertEqual(LivePhotosConverterViewModel.eligibleIds(items: items, accepted: ["c", "b", "zz"]), ["c"])
        XCTAssertEqual(LivePhotosConverterViewModel.eligibleIds(items: items, accepted: []), [])
    }

    // MARK: - Media sort

    func testMediaSortOrders() {
        let items = [
            asset("a", size: 5, taken: 200, duration: 3),
            asset("b", size: 0, taken: nil, duration: 0),
            asset("c", size: 9, taken: 100, duration: 30),
            asset("d", size: 5, taken: 300, duration: 0),
        ]
        func ids(_ order: MediaSortOrder) -> [String] { order.sorted(items) { $0 }.map(\.id) }

        XCTAssertEqual(ids(.largest), ["c", "a", "d", "b"], "Unknown size last; equal sizes keep their order")
        XCTAssertEqual(ids(.newest), ["d", "a", "c", "b"])
        XCTAssertEqual(ids(.oldest), ["b", "c", "a", "d"])
        XCTAssertEqual(ids(.longest), ["c", "a", "d", "b"], "Equal lengths (photos) fall back to size")
        XCTAssertEqual(MediaAssetFilter.apply(from: items, mediaFilter: .videos, sortOrder: .largest).map(\.id), ["c", "a"])
    }

    func testFilenameSortPutsMissingNamesFirst() {
        let assets = [
            asset("b", filename: "b.JPG"), asset("none"), asset("a", filename: "A.jpg"),
            asset("empty", filename: ""), asset("a2", filename: "a.JPG")
        ]
        for input in subsetsInBothOrders(assets) {
            let expected = [["none", "empty"], ["a", "a2"], ["b"]].flatMap { bucket in
                input.map(\.id).filter(bucket.contains)
            }
            XCTAssertEqual(MediaSortOrder.filename.sorted(input) { $0 }.map(\.id), expected)
        }
    }

    // MARK: - Group sort

    func testGroupSortOrders() {
        let groups: [[AssetSummary]] = [
            [asset("g1a", size: 1, taken: 100), asset("g1b", size: 1, taken: 500)],
            [asset("g2a", size: 50, taken: 300), asset("g2b", size: 50, taken: 50), asset("g2c", size: 0, taken: 200)],
            [asset("g3a", size: 70, taken: 400)],
        ]
        func firstIds(_ order: GroupSortOrder) -> [String] {
            order.sorted(groups) { $0 }.map { $0[0].id }
        }
        XCTAssertEqual(firstIds(.mostItems), ["g2a", "g1a", "g3a"])
        XCTAssertEqual(firstIds(.largest), ["g2a", "g3a", "g1a"])
        XCTAssertEqual(firstIds(.newest), ["g1a", "g3a", "g2a"])
        XCTAssertEqual(firstIds(.oldest), ["g2a", "g1a", "g3a"])
    }

    func testUndatedGroupsSortAsOldest() {
        let groups = [
            [asset("dated", taken: 100)], [asset("undated")],
            [asset("mixed"), asset("end", taken: 200)],
            [asset("span", taken: 80), asset("last", taken: 300)]
        ]
        for input in subsetsInBothOrders(groups) {
            let ids = input.map { $0[0].id }
            func expected(_ buckets: [[String]]) -> [String] {
                buckets.flatMap { bucket in ids.filter(bucket.contains) }
            }
            let oldest = GroupSortOrder.oldest.sorted(input) { $0 }.map { $0[0].id }
            let newest = GroupSortOrder.newest.sorted(input) { $0 }.map { $0[0].id }
            XCTAssertEqual(oldest, expected([["undated", "mixed"], ["span"], ["dated"]]))
            XCTAssertEqual(newest, expected([["span"], ["mixed"], ["dated"], ["undated"]]))
        }
    }

    private func subsetsInBothOrders<T>(_ items: [T]) -> [[T]] {
        [items, Array(items.reversed())].flatMap { order in
            (0..<(1 << order.count)).map { mask in
                order.enumerated().compactMap { mask & (1 << $0.offset) != 0 ? $0.element : nil }
            }
        }
    }

    func testLongestIsOfferedOnlyWhenVideosCanBeListed() {
        let chat = MediaCleanerViewModel(tool: .chatMedia)
        let files = LargeFilesViewModel()
        let withoutDuration: [MediaSortOrder] = [.largest, .newest, .oldest, .filename]
        let withDuration = withoutDuration + [.longest]
        let recordings = MediaCleanerViewModel(tool: .screenRecordings)
        XCTAssertEqual(MediaSortOrder.options(includingVideos: recordings.listsVideos), withDuration)

        for source in MediaFilter.allCases {
            for selected in (source == .photos ? withoutDuration : withDuration) {
                for destination in MediaFilter.allCases {
                    chat.mediaFilter = source
                    files.mediaFilter = source
                    chat.sortOrder = selected
                    files.sortOrder = selected
                    chat.mediaFilter = destination
                    files.mediaFilter = destination

                    let available = destination == .photos ? withoutDuration : withDuration
                    let expected = available.contains(selected) ? selected : .largest
                    XCTAssertEqual(MediaSortOrder.options(includingVideos: chat.listsVideos), available)
                    XCTAssertEqual(MediaSortOrder.options(includingVideos: files.mediaFilter != .photos), available)
                    XCTAssertEqual(chat.sortOrder, expected)
                    XCTAssertEqual(files.sortOrder, expected)
                }
            }
        }
    }

    func testDuplicateSortKeepsExactGroupsFirst() {
        func group(_ id: String, _ type: DuplicateType, count: Int, bytes: Int64, date: TimeInterval) -> DuplicateGroup {
            let assets = (0..<count).map { asset("\(id)-\($0)", size: bytes, taken: date) }
            return DuplicateGroup(id: id, assets: assets, bestAssetId: assets[0].id, type: type)
        }
        let groups = [group("e2", .exact, count: 2, bytes: 8, date: 30),
                      group("v3", .visual, count: 3, bytes: 3, date: 40),
                      group("e4", .exact, count: 4, bytes: 1, date: 10),
                      group("v5", .visual, count: 5, bytes: 4, date: 20)]
        let rankings: [(GroupSortOrder, [String])] = [
            (.mostItems, ["e4", "e2", "v5", "v3"]), (.largest, ["e2", "e4", "v5", "v3"]),
            (.newest, ["e2", "e4", "v3", "v5"]), (.oldest, ["e4", "e2", "v5", "v3"])
        ]
        let model = DuplicateFinderViewModel()
        for input in subsetsInBothOrders(groups) {
            model.exactGroups = input.filter { $0.type == .exact }
            model.visualGroups = input.filter { $0.type == .visual }
            for scope in DuplicateScanType.allCases {
                model.scanType = scope
                let visible = Set(input.filter { group in
                    scope == .all || (scope == .exact ? group.type == .exact : group.type == .visual)
                }.map(\.id))
                for (sort, ranking) in rankings {
                    model.groupSortOrder = sort
                    XCTAssertEqual(model.sortedGroups.map(\.id), ranking.filter(visible.contains), "\(scope), \(sort)")
                }
            }
        }
    }

    // MARK: - Swipe tab: tool order and Largest First

    func testCustomDeckFollowsTheToolOrder() {
        let assets = [asset("a", size: 15, taken: 300), asset("b", size: 40, taken: 200),
                      asset("c", size: 5, taken: 400), asset("d", size: 25, taken: 100)]
        let model = TextPhotosViewModel()
        model.photos = assets.map { TextPhoto(id: $0.id, asset: $0, characterCount: 120) }
        for order in TextPhotosViewModel.sortOptions {
            model.sortOrder = order
            let displayed = model.visiblePhotos.map(\.id)
            XCTAssertEqual(Set(displayed), Set(assets.map(\.id)))
            guard case .customAssetIds(let ids) = model.swipeReviewRoute.filter else {
                return XCTFail("Review with Swipe must carry the displayed item order")
            }
            XCTAssertEqual(ids, displayed)
            for fetched in subsetsInBothOrders(assets) {
                let available = Set(fetched.map(\.id))
                XCTAssertEqual(SwipeSessionViewModel.ordered(fetched, by: ids).map(\.id),
                               displayed.filter(available.contains))
            }
        }
    }

    func testLargestFirstDeckDropsSwipedItemsAndCollapsesBursts() {
        let all = [
            asset("small", size: 10),
            asset("swiped", size: 999),
            asset("big", size: 500),
            asset("burst1", size: 300, burst: "B"),
            asset("burst2", size: 200, burst: "B"),
            asset("unknown", size: 0),
        ]
        let deck = SwipeSessionViewModel.largestFirstDeck(all, swipedIds: ["swiped"])
        XCTAssertEqual(deck.map(\.id), ["big", "burst1", "small", "unknown"])
    }
}
