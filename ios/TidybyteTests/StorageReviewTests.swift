import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class StorageReviewTests: XCTestCase {
    func testDeviceCardRequiresOneCompleteCapacityReading() {
        XCTAssertEqual(DeviceStorageInfo.measured(total: 100, available: nil).totalCapacity, 0)
        XCTAssertEqual(DeviceStorageInfo.measured(total: nil, available: 50).totalCapacity, 0)
        XCTAssertEqual(DeviceStorageInfo.measured(total: 100, available: -1).totalCapacity, 0)
        XCTAssertEqual(DeviceStorageInfo.measured(total: 100, available: 0).usedCapacity, 100)
        XCTAssertEqual(DeviceStorageInfo.measured(total: 100, available: 150).availableCapacity, 100)
    }

    func testLimitedAccessDoesNotCountHiddenMediaAsAppStorage() {
        let dashboard = StorageDashboardViewModel()
        dashboard.deviceStorage = .measured(total: 1000, available: 200)
        dashboard.categories = [.init(id: "photos", name: "Photos", bytes: 100, count: 2, color: .blue)]
        dashboard.localCount = 2
        XCTAssertFalse(dashboard.canEstimateOtherStorage(hasFullAccess: false))
        XCTAssertTrue(dashboard.canEstimateOtherStorage(hasFullAccess: true))
        dashboard.hasUnmeasuredLocalMedia = true
        XCTAssertFalse(dashboard.canEstimateOtherStorage(hasFullAccess: true))
        dashboard.hasUnmeasuredLocalMedia = false
        dashboard.categories = [.init(id: "photos", name: "Photos", bytes: 0, count: 2, color: .blue)]
        XCTAssertFalse(dashboard.canEstimateOtherStorage(hasFullAccess: true))
    }

    func testLoadedReviewLabelsFollowLanguageWithoutReloadingTheLibrary() throws {
        let original = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(original) }
        LanguagePreferenceStore.save(.english)
        let bucket = StorageBreakdownBucket(id: "year.0", label: "Unknown", bytes: 0, count: 1, assetIds: ["a"])
        let win = try XCTUnwrap(StorageDashboardViewModel.makeWins(buckets: [
            .init(key: "screenshots", count: 1, bytes: 0, ids: ["a"])
        ]).first)
        let title = win.title
        let detail = win.detail
        let label = bucket.label
        LanguagePreferenceStore.save(.german)
        XCTAssertNotEqual(win.title, title)
        XCTAssertNotEqual(win.detail, detail)
        XCTAssertNotEqual(bucket.label, label)
    }

    func testLargestYearOrderKeepsTiesChronologicalAndPreservesDecks() {
        func year(_ year: Int, bytes: Int64) -> StorageBreakdownBucket {
            StorageBreakdownBucket(id: "year.\(year)", label: "\(year)", bytes: bytes,
                                   count: 1, assetIds: ["asset.\(year)"])
        }
        let newest = [year(2026, bytes: 0), year(2025, bytes: 20), year(2024, bytes: 20),
                      year(2023, bytes: 30), year(0, bytes: 0)]
        let largest = StorageYearOrder.largestFirst.apply(to: newest)
        XCTAssertEqual(largest.map(\.id), ["year.2023", "year.2025", "year.2024", "year.2026", "year.0"])
        XCTAssertEqual(StorageYearOrder.mostRecent.apply(to: newest).map(\.id), newest.map(\.id))
        guard case let .swipe(filter, key) = largest[0].swipeAction else {
            return XCTFail("Expected the largest year's swipe deck")
        }
        XCTAssertEqual(filter, .customAssetIds(["asset.2023"]))
        XCTAssertEqual(key, "storage.year.2023")
    }

    func testUnmeasuredMediaStillCountsAndCanBeReviewed() throws {
        var stats = MediaLibraryStats()
        stats.screenshotCount = 3
        let dashboard = StorageDashboardViewModel()
        dashboard.categories = StorageDashboardViewModel.makeCategories(from: stats)
        XCTAssertEqual(dashboard.categories.map(\.id), ["screenshots"])
        XCTAssertEqual(dashboard.totalItemCount, 3)
        XCTAssertEqual(dashboard.totalLibrarySize, 0)

        dashboard.wins = StorageDashboardViewModel.makeWins(buckets: [
            .init(key: "screenshots", count: 3, bytes: 0, ids: ["a", "b", "c"])
        ])
        let win = try XCTUnwrap(dashboard.wins.first)
        XCTAssertEqual(win.detail, L10n.string("Sizes unavailable"))
        XCTAssertEqual(dashboard.totalReclaimable, 0)
        guard case .cleanup(.screenshots) = win.action else { return XCTFail("Missing screenshot tool") }
    }

    func testPrimaryChoiceResistsDictionaryOrderChanges() {
        let buckets: [ReclaimBucketer.Bucket] = [
            .init(key: "screenshots", count: 1, bytes: 200, ids: ["a"]),
            .init(key: "livePhotos", count: 1, bytes: 200, ids: ["b"]),
            .init(key: "savedFromApps", count: 1, bytes: 100, ids: ["c"])
        ]
        let forward = StorageDashboardViewModel.makeWins(buckets: buckets)
        let reverse = StorageDashboardViewModel.makeWins(buckets: Array(buckets.reversed()))
        XCTAssertEqual(forward.map(\.id), reverse.map(\.id))
        XCTAssertEqual(forward.map(\.bytes), [200, 200, 100])
    }

    func testReviewTargetsFitWithLargeTextAndNarrowCards() throws {
        let win = try XCTUnwrap(StorageDashboardViewModel.makeWins(buckets: [
            .init(key: "largeVideos", count: 245, bytes: 123_000_000_000, ids: [])
        ]).first)
        for width: CGFloat in [320, 466, 669, 744, 1024] {
            let cardWidth = min(width, 700) - 4 * Spacing.lg
            for primary in [true, false] {
                for typeSize in [DynamicTypeSize.large, .accessibility5] {
                    let view = StorageReviewLabel(win: win, primary: primary)
                        .environment(\.dynamicTypeSize, typeSize)
                        .environment(\.horizontalSizeClass, width < 600 ? .compact : .regular)
                    let host = UIHostingController(rootView: view)
                    let size = host.sizeThatFits(in: CGSize(width: cardWidth, height: .greatestFiniteMagnitude))
                    XCTAssertLessThanOrEqual(size.width, cardWidth + 0.5)
                    XCTAssertGreaterThanOrEqual(size.height, 44)
                }
            }
        }
    }
}
