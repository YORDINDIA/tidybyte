import Observation
import XCTest
@testable import Tidybyte

/// The Video Compression list on a large library: the display order is built
/// when the rows change, not on every render, and a progress tick edits one row
/// without sorting or redrawing the list.
@MainActor
final class VideoCompressionListPerformanceTests: XCTestCase {
    // MARK: - Helpers

    private func asset(
        _ id: String,
        size: Int64 = 100,
        date: Date? = nil,
        duration: TimeInterval = 10
    ) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .video, creationDate: date, modificationDate: nil,
            pixelWidth: 1920, pixelHeight: 1080, duration: duration, fileSize: size,
            filename: nil, isFavorite: false, isBurst: false, burstIdentifier: nil,
            isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true
        )
    }

    private func day(_ number: Double) -> Date {
        Date(timeIntervalSince1970: number * 86_400)
    }

    /// Ties on size, on date (including none) and on duration, on purpose.
    private func sample() -> [VideoItem] {
        [
            asset("a", size: 10, date: day(3), duration: 5),
            asset("b", size: 30, date: day(1), duration: 5),
            asset("c", size: 20, date: day(2), duration: 9),
            asset("d", size: 30, date: nil, duration: 0)
        ].map { VideoItem(id: $0.id, asset: $0) }
    }

    private func makeModel(_ items: [VideoItem]) -> VideoCompressionViewModel {
        let model = VideoCompressionViewModel()
        model.videos = items
        return model
    }

    // MARK: - Order

    func testSortedIdsKeepTheOrderEveryOptionAlwaysProduced() {
        let items = sample()
        let expected: [MediaSortOrder: [String]] = [
            // The tie between b and d keeps the library order.
            .largest: ["b", "d", "c", "a"],
            // No date counts as the oldest.
            .newest: ["a", "c", "b", "d"],
            .oldest: ["d", "b", "c", "a"],
            // Equal lengths put the larger file first.
            .longest: ["c", "b", "a", "d"]
        ]
        for order in VideoCompressionViewModel.sortOptions {
            XCTAssertEqual(VideoListLayout.sortedIds(items, by: order), expected[order], "\(order)")
            // The formula the screen used before the order was stored.
            XCTAssertEqual(VideoListLayout.sortedIds(items, by: order),
                           order.sorted(items, asset: \.asset).map(\.id), "\(order)")
        }
    }

    func testTheViewModelListsRowsInTheSortedOrderAndFollowsTheSortOption() {
        let model = makeModel(sample())
        XCTAssertEqual(model.sortedIds, ["b", "d", "c", "a"])
        XCTAssertEqual(model.sortedAssets.map(\.id), ["b", "d", "c", "a"])
        for order in VideoCompressionViewModel.sortOptions {
            model.sortOrder = order
            let expected = VideoListLayout.sortedIds(sample(), by: order)
            XCTAssertEqual(model.sortedIds, expected, "\(order)")
            XCTAssertEqual(model.sortedAssets.map(\.id), expected, "\(order)")
            for (position, id) in expected.enumerated() {
                XCTAssertEqual(model.sortedPosition(of: id), position, "\(order) \(id)")
            }
            // The rows keep the library order whatever the screen shows.
            XCTAssertEqual(model.videos.map(\.id), ["a", "b", "c", "d"])
        }
    }

    // MARK: - Editing one row

    func testAProgressTickEditsOneRowAndNeverReordersOrShowsAStaleCopy() {
        let model = makeModel(sample())
        model.sortOrder = .oldest
        let order = model.sortedIds
        XCTAssertEqual(order, ["d", "b", "c", "a"])

        for step in 1...5 {
            model.setCompressionState(.exporting(Float(step) / 5), at: 2)
            XCTAssertEqual(model.sortedIds, order)
            XCTAssertEqual(model.videos.map(\.id), ["a", "b", "c", "d"])
            guard case .exporting(let progress)? = model.item(id: "c")?.compressionState else {
                return XCTFail("The row did not take the new state")
            }
            XCTAssertEqual(progress, Float(step) / 5)
        }
        for id in ["a", "b", "d"] {
            guard case .waiting? = model.item(id: id)?.compressionState else {
                return XCTFail("A tick changed another row: \(id)")
            }
        }
        // A new sort option shows the state the row has now.
        model.sortOrder = .largest
        guard case .exporting(let progress)? = model.item(id: "c")?.compressionState else {
            return XCTFail("The sort dropped the row's state")
        }
        XCTAssertEqual(progress, 1)
        XCTAssertEqual(model.sortedIds, ["b", "d", "c", "a"])
    }

    func testAnEditOutsideTheRowsStillRebuildsTheLayout() {
        let model = makeModel(sample())
        // A direct write, as a test or a helper makes it, is not an in-place edit.
        model.videos[0] = VideoItem(id: "z", asset: asset("z", size: 99))
        XCTAssertEqual(model.sortedIds, ["z", "b", "d", "c"])
        XCTAssertNil(model.item(id: "a"))
        XCTAssertEqual(model.item(id: "z")?.asset.fileSize, 99)
        XCTAssertEqual(model.totalBytes, 99 + 30 + 20 + 30)
    }

    func testQualityPicksUpdateTheSelectionSummaryWithoutReordering() throws {
        let model = makeModel(sample())
        let presets = CompressionPreset.presets
        let low = try XCTUnwrap(presets.last)
        let mid = presets[1]
        let order = model.sortedIds

        model.selectedIds = ["a", "b"]
        XCTAssertEqual(model.selectedSize, 40)
        XCTAssertEqual(model.selectedPreset?.id, presets[0].id)

        model.setPresetForSelected(low)
        XCTAssertEqual(model.selectedPreset?.id, low.id)
        XCTAssertEqual(model.item(id: "a")?.selectedPreset.id, low.id)
        XCTAssertEqual(model.item(id: "b")?.selectedPreset.id, low.id)
        XCTAssertEqual(model.item(id: "c")?.selectedPreset.id, presets[0].id)

        model.setPreset(mid, for: "a")
        XCTAssertNil(model.selectedPreset, "Mixed qualities have no shared preset")
        model.setPreset(mid, for: "b")
        XCTAssertEqual(model.selectedPreset?.id, mid.id)

        // A row that is not selected does not touch the selection.
        model.setPreset(low, for: "c")
        XCTAssertEqual(model.selectedPreset?.id, mid.id)
        XCTAssertEqual(model.sortedIds, order)

        model.selectedIds = []
        XCTAssertNil(model.selectedPreset)
        XCTAssertEqual(model.selectedSize, 0)
    }

    func testAnEditToAnUnknownRowIsIgnored() {
        let model = makeModel(sample())
        model.setPreset(CompressionPreset.presets[2], for: "missing")
        model.setCompressionState(.copySaved, at: 99)
        model.setCompressionState(.copySaved, at: -1)
        XCTAssertEqual(model.sortedIds, ["b", "d", "c", "a"])
        XCTAssertNil(model.item(id: "missing"))
    }

    // MARK: - Removal

    func testRemovingRowsUpdatesEveryDerivedValue() {
        let model = makeModel(sample())
        model.selectedIds = ["b", "c"]
        XCTAssertEqual(model.selectedSize, 50)
        XCTAssertEqual(model.videoCount, 4)
        XCTAssertEqual(model.totalBytes, 90)

        model.videos.removeAll { $0.id == "b" }
        model.selectedIds.subtract(["b"])
        XCTAssertEqual(model.sortedIds, ["d", "c", "a"])
        XCTAssertEqual(model.sortedAssets.map(\.id), ["d", "c", "a"])
        XCTAssertEqual(model.sortedPosition(of: "a"), 2)
        XCTAssertNil(model.sortedPosition(of: "b"))
        XCTAssertNil(model.item(id: "b"))
        XCTAssertEqual(model.videoCount, 3)
        XCTAssertEqual(model.totalBytes, 60)
        XCTAssertEqual(model.selectedSize, 20)
        XCTAssertFalse(model.allSelected)

        model.selectAll()
        XCTAssertTrue(model.allSelected)
        XCTAssertEqual(model.selectedSize, 60)

        model.videos = []
        XCTAssertEqual(model.sortedIds, [])
        XCTAssertEqual(model.videoCount, 0)
        XCTAssertFalse(model.allSelected)
    }

    func testARowEditedBeforeARemovalKeepsItsStateAfterIt() {
        let model = makeModel(sample())
        model.setCompressionState(.copySaved, at: 2)
        model.videos.removeAll { $0.id == "a" }
        guard case .copySaved? = model.item(id: "c")?.compressionState else {
            return XCTFail("The row lost its state when an earlier row left")
        }
        // The cached index moved with the list.
        model.setCompressionState(.exporting(0.5), at: 1)
        guard case .exporting? = model.item(id: "c")?.compressionState else {
            return XCTFail("The state landed on another row")
        }
    }

    // MARK: - Repeated ids

    func testARepeatedIdDoesNotTrapAndIsListedOnce() {
        let items = ["a", "b", "a"].map { VideoItem(id: $0, asset: asset($0)) }
        XCTAssertEqual(VideoListLayout.indexById(items), ["a": 0, "b": 1])
        XCTAssertEqual(VideoListLayout.sortedIds(items, by: .largest), ["a", "b"])
        XCTAssertEqual(VideoListLayout.positionById(["a", "b", "a"]), ["a": 0, "b": 1])

        let model = makeModel(items)
        XCTAssertEqual(model.sortedIds, ["a", "b"])
        XCTAssertEqual(model.sortedAssets.count, 2)
        XCTAssertEqual(model.videoCount, 3)
        model.setCompressionState(.copySaved, at: 2)
        model.setPreset(CompressionPreset.presets[1], for: "a")
        XCTAssertEqual(model.item(id: "a")?.selectedPreset.id, CompressionPreset.presets[1].id)
        XCTAssertEqual(model.sortedIds, ["a", "b"])
    }

    // MARK: - What a tick redraws

    func testAProgressTickInvalidatesTheRowAndNotTheListOrTheBars() {
        let model = makeModel(sample())
        model.selectedIds = ["a"]
        let list = XCTestExpectation(description: "something the list reads changed")
        withObservationTracking {
            _ = model.sortedIds
            _ = model.sortedAssets
            _ = model.videoCount
            _ = model.totalBytes
            _ = model.selectedSize
            _ = model.selectedPreset
            _ = model.allSelected
            _ = model.sortedPosition(of: "a")
        } onChange: {
            list.fulfill()
        }
        let row = XCTestExpectation(description: "the row's item changed")
        withObservationTracking {
            _ = model.item(id: "a")
        } onChange: {
            row.fulfill()
        }

        model.setCompressionState(.exporting(0.4), at: 0)
        model.setPreset(CompressionPreset.presets[2], for: "b")

        XCTAssertEqual(XCTWaiter.wait(for: [row], timeout: 0), .completed)
        XCTAssertEqual(XCTWaiter.wait(for: [list], timeout: 0), .timedOut,
                       "A tick must not redraw what the list and the bars read")
    }

    func testAStructuralChangeInvalidatesTheList() {
        let model = makeModel(sample())
        let list = XCTestExpectation(description: "the order changed")
        withObservationTracking {
            _ = model.sortedIds
        } onChange: {
            list.fulfill()
        }
        model.videos.removeAll { $0.id == "a" }
        XCTAssertEqual(XCTWaiter.wait(for: [list], timeout: 0), .completed)
    }

    func testARebuildThatChangesNothingLeavesTheListAlone() {
        let model = makeModel(sample())
        let list = XCTestExpectation(description: "the order was assigned again")
        withObservationTracking {
            _ = model.sortedIds
            _ = model.sortedAssets
            _ = model.videoCount
            _ = model.totalBytes
        } onChange: {
            list.fulfill()
        }
        // The same rows again, as a pull-to-refresh that found nothing new.
        model.videos = sample()
        XCTAssertEqual(XCTWaiter.wait(for: [list], timeout: 0), .timedOut)
    }

    // MARK: - Large lists

    func testTwoThousandTicksLeaveTheOrderAndTheOtherRowsAlone() {
        let count = 2_000
        let items = (0..<count).map { index in
            VideoItem(id: "v\(index)", asset: asset("v\(index)", size: Int64((index * 7919) % 1_000)))
        }
        let model = makeModel(items)
        let order = model.sortedIds
        XCTAssertEqual(order.count, count)
        XCTAssertEqual(order, VideoListLayout.sortedIds(items, by: .largest))
        for tick in 0..<count {
            model.setCompressionState(.exporting(Float(tick % 100) / 100), at: tick)
        }
        XCTAssertEqual(model.sortedIds, order)
        XCTAssertEqual(model.videos.map(\.id), items.map(\.id))
        XCTAssertEqual(model.totalBytes, items.reduce(0) { $0 + $1.asset.fileSize })
    }

    // MARK: - Entrance delay

    func testOnlyTheFirstRowsEnterOneAfterAnother() {
        XCTAssertEqual(VideoListLayout.staggerDelay(forRow: 0), 0)
        XCTAssertEqual(VideoListLayout.staggerDelay(forRow: 1), 0.03, accuracy: 1e-9)
        XCTAssertEqual(VideoListLayout.staggerDelay(forRow: 11), 0.33, accuracy: 1e-9)
        for row in [12, 13, 100, 3_000, 25_000, Int.max] {
            XCTAssertEqual(VideoListLayout.staggerDelay(forRow: row), 0, "row \(row)")
        }
        XCTAssertEqual(VideoListLayout.staggerDelay(forRow: -1), 0)
        let longest = (0..<30_000).map { VideoListLayout.staggerDelay(forRow: $0) }.max() ?? 0
        XCTAssertLessThan(longest, 0.5)
    }

    // MARK: - History

    func testHistoryTotalsCountOnlyCompletedRows() {
        func record(_ original: Int64, _ compressed: Int64, _ outcome: CompressionOutcome) -> CompressionRecord {
            CompressionRecord(assetLocalIdentifier: UUID().uuidString, originalSizeBytes: original,
                              compressedSizeBytes: compressed, exportPreset: "720p", outcome: outcome.rawValue)
        }
        let records = [
            record(80, 30, .completed), record(80, 0, .failed), record(0, 0, .skipped),
            record(200, 0, .pending), record(300, 180, .completed), record(50, 50, .kept)
        ]
        let totals = CompressionHistoryView.totals(of: records)
        XCTAssertEqual(totals.completed, 2)
        XCTAssertEqual(totals.saved, 50 + 120)
        let empty = CompressionHistoryView.totals(of: [])
        XCTAssertEqual(empty.completed, 0)
        XCTAssertEqual(empty.saved, 0)
    }

    func testHistoryLargestKeepsQueryOrderForEqualSizes() {
        let sizes: [Int64] = [5, 9, 5, 9, 1, 5]
        let newestFirst = sizes.enumerated().map { index, size in
            CompressionRecord(assetLocalIdentifier: String(index), originalSizeBytes: size,
                              compressedSizeBytes: 1, exportPreset: "720p")
        }
        let ids = CompressionHistoryView.sortedRecords(newestFirst, by: .largest).map(\.assetLocalIdentifier)
        XCTAssertEqual(ids, ["1", "3", "0", "2", "5", "4"])
    }
}
