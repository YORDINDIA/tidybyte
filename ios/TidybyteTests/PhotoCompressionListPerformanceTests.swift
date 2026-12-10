import Observation
import XCTest
@testable import Tidybyte

/// The Photo Compression list on a large library: the display order is stored
/// and changes only with the list or the sort order, a row edit writes in
/// place, a repeated id never traps, and only the first rows are staggered.
@MainActor
final class PhotoCompressionListPerformanceTests: XCTestCase {
    private func asset(_ id: String, size: Int64 = 3_000_000, taken: TimeInterval? = nil) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo, creationDate: taken.map { Date(timeIntervalSince1970: $0) },
            modificationDate: nil, pixelWidth: 4000, pixelHeight: 3000, duration: 0, fileSize: size,
            filename: "\(id).JPG", isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
    }

    /// Library order with many ties in size and date, so the tie rules matter.
    private func library(count: Int) -> [AssetSummary] {
        var state: UInt64 = 0x9E37_79B9_7F4A_7C15
        func next(_ bound: Int) -> Int {
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int((state >> 33) % UInt64(bound))
        }
        return (0..<count).map { index in
            asset("id-\(index)", size: Int64(1 + next(8)) * 1_000_000, taken: next(5) == 0 ? nil : TimeInterval(next(12)))
        }
    }

    private func makeModel(_ sortOrder: PhotoCompressionSortOrder = .recentlyAdded) -> PhotoCompressionViewModel {
        // `sortOrder` is saved to the preferences; leave them as found.
        addTeardownBlock { UserDefaults.standard.removeObject(forKey: AppPreferences.Key.photoCompressionSortOrder) }
        let model = PhotoCompressionViewModel()
        model.sortOrder = sortOrder
        return model
    }

    /// The order the screen used before the order was stored: sort the assets,
    /// then look every id up in a dictionary of the items.
    private func previousFormula(_ items: [PhotoItem], _ order: PhotoCompressionSortOrder) -> [String] {
        let byId = Dictionary(uniqueKeysWithValues: items.map { ($0.id, $0) })
        return PhotoCompressionSortOrder.ordered(items.map(\.asset), by: order).compactMap { byId[$0] }.map(\.id)
    }

    func testStoredOrderMatchesThePreviousFormulaForEverySortOrder() {
        let items = library(count: 300).map { PhotoItem(id: $0.id, asset: $0) }
        for order in PhotoCompressionSortOrder.allCases {
            let expected = previousFormula(items, order)
            XCTAssertEqual(PhotoCompressionListLogic.displayIds(of: items.map(\.asset), by: order), expected, "\(order)")
            let model = makeModel(order)
            model.photos = items
            XCTAssertEqual(model.sortedIds, expected, "\(order)")
            XCTAssertEqual(model.listedCount, items.count)
            XCTAssertEqual(model.displayAssets.map(\.id), expected, "\(order)")
        }
    }

    func testChangingTheSortOrderReordersTheSameRows() {
        let items = library(count: 120).map { PhotoItem(id: $0.id, asset: $0) }
        let model = makeModel(.recentlyAdded)
        model.photos = items
        for order in [PhotoCompressionSortOrder.largestFirst, .dateTaken, .recentlyAdded] {
            model.sortOrder = order
            XCTAssertEqual(model.sortedIds, previousFormula(items, order), "\(order)")
            XCTAssertEqual(model.photos.map(\.id), items.map(\.id), "the rows stay in library order")
        }
    }

    func testARowEditChangesTheItemAndNeverTheOrder() {
        let items = library(count: 50).map { PhotoItem(id: $0.id, asset: $0) }
        for order in PhotoCompressionSortOrder.allCases {
            let model = makeModel(order)
            model.photos = items
            let order0 = model.sortedIds
            let assets0 = model.displayAssets.map(\.id)
            let target = items[7].id
            let preset = PhotoCompressionPreset.maxSize(megabytes: 2)

            model.setCompressionState(.exporting(0.4), at: 7)
            model.setPreset(preset, for: target)
            model.setCompressionState(.copySaved, at: 9)

            XCTAssertEqual(model.sortedIds, order0, "\(order): an edit never re-sorts")
            XCTAssertEqual(model.displayAssets.map(\.id), assets0)
            guard let current = model.item(id: target) else { return XCTFail("row missing") }
            XCTAssertEqual(current.selectedPreset.id, preset.id, "the row reads the edited copy")
            guard case .exporting(let progress) = current.compressionState else { return XCTFail("state lost") }
            XCTAssertEqual(progress, 0.4, accuracy: 0.0001)
            guard case .copySaved = model.item(id: items[9].id)?.compressionState else { return XCTFail("state lost") }
            guard case .waiting = model.item(id: items[8].id)?.compressionState else { return XCTFail("untouched row changed") }
        }
    }

    func testRemovingRowsKeepsTheOrderOfTheRest() {
        let items = library(count: 200).map { PhotoItem(id: $0.id, asset: $0) }
        let removed: Set<String> = Set(stride(from: 0, to: 200, by: 3).map { "id-\($0)" } + ["not-listed"])
        for order in PhotoCompressionSortOrder.allCases {
            let model = makeModel(order)
            model.photos = items
            model.removePhotos(removed)
            let rest = items.filter { !removed.contains($0.id) }
            XCTAssertEqual(model.photos.map(\.id), rest.map(\.id), "\(order)")
            XCTAssertEqual(model.sortedIds, previousFormula(rest, order), "\(order): same as sorting what is left")
            XCTAssertEqual(model.displayAssets.map(\.id), model.sortedIds)
            XCTAssertEqual(model.listedCount, rest.count)
            XCTAssertNil(model.item(id: "id-0"))
            XCTAssertEqual(model.item(id: "id-1")?.id, "id-1")
            model.setPreset(PhotoCompressionPreset.maxSize(megabytes: 5), for: "id-1")
            XCTAssertEqual(model.item(id: "id-1")?.selectedPreset.targetBytes, 5_000_000, "the lookup is current after a removal")
        }
    }

    func testRepeatedIdsNeverTrap() {
        let first = asset("a", size: 1_000_000, taken: 1)
        let repeated = asset("a", size: 9_000_000, taken: 9)
        let items = [PhotoItem(id: "a", asset: first), PhotoItem(id: "b", asset: asset("b", taken: 5)),
                     PhotoItem(id: "a", asset: repeated)]
        for order in PhotoCompressionSortOrder.allCases {
            let model = makeModel(order)
            model.photos = items
            XCTAssertEqual(Set(model.sortedIds), ["a", "b"], "\(order)")
            XCTAssertEqual(model.sortedIds.count, 2, "a row id is listed once")
            XCTAssertEqual(model.item(id: "a")?.asset.fileSize, 1_000_000, "the first row of a repeated id wins")
            XCTAssertEqual(model.displayAssets.count, 2)
            model.removePhotos(["a"])
            XCTAssertEqual(model.photos.map(\.id), ["b"])
            XCTAssertEqual(model.sortedIds, ["b"])
        }
        XCTAssertEqual(PhotoCompressionListLogic.indexByFirstId(["a", "b", "a"]), ["a": 0, "b": 1])
        XCTAssertEqual(PhotoCompressionListLogic.displayIds(of: items.map(\.asset), by: .recentlyAdded).count, 2)
    }

    func testRemovingAndLookupHelpers() {
        XCTAssertEqual(PhotoCompressionListLogic.removing(["b"], from: ["a", "b", "c"]), ["a", "c"])
        XCTAssertEqual(PhotoCompressionListLogic.removing([], from: ["a", "b"]), ["a", "b"])
        XCTAssertEqual(PhotoCompressionListLogic.indexByFirstId([]), [:])
        let model = makeModel()
        XCTAssertNil(model.item(id: "none"))
        XCTAssertEqual(model.displayAssets.count, 0)
        XCTAssertEqual(model.listedCount, 0)
        XCTAssertFalse(model.allSelected)
    }

    func testOnlyTheFirstRowsAreStaggered() {
        let step = PhotoCompressionListLogic.staggerStep
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: 0), 0)
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: 3), 3 * step, accuracy: 1e-9)
        let last = PhotoCompressionListLogic.staggeredRowCount - 1
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: last), Double(last) * step, accuracy: 1e-9)
        XCTAssertLessThanOrEqual(Double(last) * step, FadeSlideInModifier.maxDelay, "never reaches the modifier's cap")
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: PhotoCompressionListLogic.staggeredRowCount), 0)
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: 3_000), 0, "row 3,000 does not wait")
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: nil), 0)
        XCTAssertEqual(PhotoCompressionListLogic.staggerDelay(rank: -1), 0)

        let order = (0..<3_001).map { "id-\($0)" }
        XCTAssertEqual(PhotoCompressionListLogic.leadingRank(of: "id-4", in: order), 4)
        XCTAssertNil(PhotoCompressionListLogic.leadingRank(of: "id-3000", in: order))
        XCTAssertNil(PhotoCompressionListLogic.leadingRank(of: "missing", in: order))
        XCTAssertNil(PhotoCompressionListLogic.leadingRank(of: "id-0", in: []))
    }

    func testStaggerDelayForRowsOfALargeList() {
        let items = (0..<3_001).map { PhotoItem(id: "id-\($0)", asset: asset("id-\($0)")) }
        let model = makeModel(.recentlyAdded)
        model.photos = items
        // Recently added lists the last library row first.
        XCTAssertEqual(model.sortedIds.first, "id-3000")
        XCTAssertEqual(model.staggerDelay(for: "id-3000"), 0)
        XCTAssertEqual(model.staggerDelay(for: "id-2997"), 3 * PhotoCompressionListLogic.staggerStep, accuracy: 1e-9)
        XCTAssertEqual(model.staggerDelay(for: "id-0"), 0, "the last row of 3,001 waits for nothing")
    }

    func testLargeListBuildsOnceAndEditsStayInPlace() {
        let count = 25_000
        let items = (0..<count).map { PhotoItem(id: "id-\($0)", asset: asset("id-\($0)", size: Int64($0 % 97) + 1)) }
        let model = makeModel(.largestFirst)
        model.photos = items
        XCTAssertEqual(model.sortedIds.count, count)
        XCTAssertEqual(Set(model.sortedIds).count, count)
        let order = model.sortedIds
        for index in stride(from: 0, to: count, by: 5) {
            model.setCompressionState(.exporting(0.5), at: index)
        }
        XCTAssertEqual(model.sortedIds, order)
        XCTAssertEqual(model.item(id: "id-24995")?.id, "id-24995")
        XCTAssertEqual(model.listedCount, count)
    }

    func testSelectionSizeFollowsSelectionRefreshAndRemoval() {
        let model = makeModel()
        func item(_ id: String, _ size: Int64) -> PhotoItem {
            PhotoItem(id: id, asset: asset(id, size: size))
        }

        model.photos = [item("a", 11), item("b", 22)]
        XCTAssertEqual(model.selectedSize, 0)
        model.toggleSelection("a")
        XCTAssertEqual(model.selectedSize, 11)
        model.toggleSelection("b")
        XCTAssertEqual(model.selectedSize, 33)

        // A refresh may keep the count while replacing a row or its file size.
        model.photos = [item("a", 110), item("c", 330)]
        XCTAssertEqual(model.selectedSize, 110)
        XCTAssertEqual(model.sortedIds, ["c", "a"])
        model.removePhotos(["a"])
        XCTAssertEqual(model.selectedSize, 0, "A removed row contributes nothing even before its pick is cleared")
        model.selectAll()
        XCTAssertEqual(model.selectedSize, 330)
        model.deselectAll()
        XCTAssertEqual(model.selectedSize, 0)
    }

    func testProgressInvalidatesRowsWithoutInvalidatingSelectedSize() {
        let model = makeModel()
        model.photos = [PhotoItem(id: "a", asset: asset("a", size: 11))]
        model.toggleSelection("a")
        let size = XCTestExpectation(description: "Selected bytes changed")
        withObservationTracking {
            _ = model.selectedSize
        } onChange: {
            size.fulfill()
        }
        let row = XCTestExpectation(description: "Row state changed")
        withObservationTracking {
            _ = model.item(id: "a")
        } onChange: {
            row.fulfill()
        }

        model.setCompressionState(.exporting(0.4), at: 0)

        XCTAssertEqual(XCTWaiter.wait(for: [row], timeout: 0), .completed)
        XCTAssertEqual(XCTWaiter.wait(for: [size], timeout: 0), .timedOut)
        XCTAssertEqual(model.selectedSize, 11)
    }

    func testSelectedPresetIsSharedOrMixed() {
        let items = library(count: 6).map { PhotoItem(id: $0.id, asset: $0) }
        let model = makeModel()
        model.photos = items
        XCTAssertNil(model.selectedPreset, "nothing selected")
        model.selectedIds = [items[0].id, items[1].id]
        XCTAssertEqual(model.selectedPreset?.id, PhotoCompressionPreset.presets[0].id)
        model.setPreset(PhotoCompressionPreset.presets[1], for: items[1].id)
        XCTAssertNil(model.selectedPreset, "mixed")
        model.setPresetForSelected(PhotoCompressionPreset.presets[2])
        XCTAssertEqual(model.selectedPreset?.id, PhotoCompressionPreset.presets[2].id)
        model.selectedIds = []
    }

    func testCandidateCountMatchesTheCandidateList() {
        let assets = library(count: 400)
        for showAll in [true, false] {
            for copies in [Set<String>(), ["id-3", "id-10"]] {
                XCTAssertEqual(
                    PhotoCompressionPolicy.candidateCount(in: assets, excluding: copies, showAll: showAll),
                    PhotoCompressionPolicy.candidates(from: assets, excluding: copies, showAll: showAll).count
                )
            }
        }
    }
}
