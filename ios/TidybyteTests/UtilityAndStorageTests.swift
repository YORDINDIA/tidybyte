import XCTest
import SwiftUI
import UIKit
@testable import Tidybyte

final class UtilityAndStorageTests: XCTestCase {

    func testSetToggleInsertsThenRemoves() {
        var set: Set<String> = []
        set.toggle("a")
        XCTAssertTrue(set.contains("a"))
        set.toggle("a")
        XCTAssertFalse(set.contains("a"))
    }

    func testDeviceUsedCapacityIsNonNegativeWhenAvailableExceedsTotal() {
        // available-for-important-usage can momentarily exceed total capacity.
        let info = DeviceStorageInfo(totalCapacity: 100, availableCapacity: 150)
        XCTAssertEqual(info.usedCapacity, 0)
    }

    func testDeviceUsedCapacityNormalCase() {
        let info = DeviceStorageInfo(totalCapacity: 256_000_000_000, availableCapacity: 56_000_000_000)
        XCTAssertEqual(info.usedCapacity, 200_000_000_000)
    }

    // (burstBadgeCount test removed with the helper itself, E8: it asserted
    // `groups.count == groups.count` — a tautology around an inlined value.)

    @MainActor
    func testOnDeviceMediaExcludesICloudOnly() {
        let vm = StorageDashboardViewModel()
        vm.categories = [StorageCategory(id: "photos", name: "Photos", bytes: 100, count: 1, color: .blue)]
        vm.iCloudOnlySize = 40
        // 100 total library − 40 iCloud-only = 60 locally resident.
        XCTAssertEqual(vm.onDeviceMediaSize, 60)
    }

    @MainActor
    func testAppsAndOtherIsUsedMinusOnDeviceMedia() {
        let vm = StorageDashboardViewModel()
        vm.categories = [StorageCategory(id: "photos", name: "Photos", bytes: 100, count: 1, color: .blue)]
        vm.iCloudOnlySize = 40
        vm.deviceStorage = DeviceStorageInfo(totalCapacity: 1000, availableCapacity: 900) // used = 100
        // used 100 − on-device media 60 = 40 for apps/system/other.
        XCTAssertEqual(vm.appsAndOtherSize, 40)
    }

    @MainActor
    func testAppsAndOtherClampsToZeroWhenMediaExceedsUsed() {
        let vm = StorageDashboardViewModel()
        vm.categories = [StorageCategory(id: "photos", name: "Photos", bytes: 200, count: 1, color: .blue)]
        vm.iCloudOnlySize = 0
        vm.deviceStorage = DeviceStorageInfo(totalCapacity: 100, availableCapacity: 0) // used = 100
        // on-device media (200) > used (100) → clamp to 0 rather than render negative.
        XCTAssertEqual(vm.appsAndOtherSize, 0)
    }

    // MARK: - Thumbnail cache staleness is scoped per asset (PR #2 finding)

    /// The eviction counter used to be global, so editing asset B discarded a
    /// perfectly fresh in-flight load of unrelated asset A — and the next scroll
    /// re-fetched from disk for no reason.
    func testImageCacheStampIsScopedPerAsset() async {
        let cache = ImageCache(countLimit: 10, totalCostLimit: 1_000_000)
        let image = makeTestImage()
        let stampA = await cache.stamp(for: "a")
        let stampB = await cache.stamp(for: "b")

        await cache.removeAllVariants(of: "b")

        let storedA = await cache.setImage(image, for: ImageCache.key(for: "a", size: CGSize(width: 200, height: 200)), ifStamp: stampA)
        XCTAssertTrue(storedA, "an edit of another asset must not invalidate this load")

        let storedB = await cache.setImage(image, for: ImageCache.key(for: "b", size: CGSize(width: 200, height: 200)), ifStamp: stampB)
        XCTAssertFalse(storedB, "this asset's own eviction must refuse the stale store")
    }

    /// A global flush (`removeAll`) invalidates every in-flight load, including
    /// ones whose per-asset version did not move.
    func testImageCacheStampRejectsAfterGlobalFlush() async {
        let cache = ImageCache(countLimit: 10, totalCostLimit: 1_000_000)
        let stamp = await cache.stamp(for: "a")

        await cache.removeAll()

        let stored = await cache.setImage(makeTestImage(), for: ImageCache.key(for: "a", size: CGSize(width: 200, height: 200)), ifStamp: stamp)
        XCTAssertFalse(stored)
    }

    func testThumbnailCacheRejectsPriorRevisionsForEveryDecodeVariant() async {
        let cache = ImageCache()
        let image = makeTestImage()
        let a = Date(timeIntervalSince1970: 1_000)
        let b = Date(timeIntervalSince1970: 1_001)

        for size in [CGSize(width: 200, height: 200), CGSize(width: 600, height: 600)] {
            for fit in [false, true] {
                let unversioned = ImageCache.key(for: "photo", size: size, fit: fit)
                let original = ImageCache.key(for: "photo", modificationDate: a, size: size, fit: fit)
                let revised = ImageCache.key(for: "photo", modificationDate: b, size: size, fit: fit)

                await cache.setImage(image, for: original)
                await cache.setImage(image, for: original.degradedVariant)
                let miss = await cache.image(for: revised)
                let degradedMiss = await cache.image(for: revised.degradedVariant)
                let unknown = await cache.image(for: unversioned)
                XCTAssertNil(miss)
                XCTAssertNil(degradedMiss)
                XCTAssertNil(unknown)

                let stamp = await cache.stamp(for: "photo")
                await cache.setImage(image, for: revised)
                await cache.removeImage(for: original)
                let replaced = await cache.image(for: original)
                let hit = await cache.image(for: revised)
                XCTAssertNil(replaced)
                XCTAssertNotNil(hit)

                await cache.removeAllVariants(of: "photo")
                let staleWasStored = await cache.setImage(image, for: original.degradedVariant, ifStamp: stamp)
                let clearedSharp = await cache.image(for: revised)
                let clearedDegraded = await cache.image(for: original.degradedVariant)
                XCTAssertFalse(staleWasStored)
                XCTAssertNil(clearedSharp)
                XCTAssertNil(clearedDegraded)
            }
        }
    }

    func testThumbnailWritesFollowInvalidationsSinceEachLoadsOwnStamp() async {
        enum Change: CaseIterable {
            case unrelated, editA, editB, flush

            func apply(to cache: ImageCache) async {
                switch self {
                case .unrelated: await cache.removeAllVariants(of: "other")
                case .editA: await cache.removeAllVariants(of: "a")
                case .editB: await cache.removeAllVariants(of: "b")
                case .flush: await cache.removeAll()
                }
            }

            func invalidates(_ id: String) -> Bool {
                self == .flush || (self == .editA && id == "a") || (self == .editB && id == "b")
            }
        }
        let image = makeTestImage()
        for first in Change.allCases {
            for second in Change.allCases {
                for last in Change.allCases {
                    let cache = ImageCache()
                    let a = await cache.stamp(for: "a")
                    await first.apply(to: cache)
                    let b = await cache.stamp(for: "b")
                    await second.apply(to: cache)
                    for (id, stamp, valid) in [("a", a, !first.invalidates("a") && !second.invalidates("a")),
                                               ("b", b, !second.invalidates("b"))] {
                        let wrote = await cache.setImage(image, for: ImageCache.key(for: id, size: CGSize(width: 200, height: 200)), ifStamp: stamp)
                        XCTAssertEqual(wrote, valid)
                    }
                    await last.apply(to: cache)
                    for (id, stamp, changes) in [("a", a, [first, second, last]), ("b", b, [second, last])] {
                        let wrote = await cache.setImage(image, for: ImageCache.key(for: id, size: CGSize(width: 200, height: 200)), ifStamp: stamp)
                        XCTAssertEqual(wrote, !changes.contains { $0.invalidates(id) })
                        let fresh = await cache.stamp(for: id)
                        let reloaded = await cache.setImage(image, for: ImageCache.key(for: id, size: CGSize(width: 200, height: 200)), ifStamp: fresh)
                        XCTAssertTrue(reloaded)
                    }
                }
            }
        }
    }

    // MARK: - Resource cache

    func testResourceCacheReusesAnUnchangedAsset() {
        let cache = ResourceCache()
        let date = Date(timeIntervalSince1970: 1_000)
        var reads = 0
        for _ in 0..<2 {
            _ = cache.resources(id: "a", modifiedAt: date, stamp: cache.stamp()) { reads += 1; return facts() }
        }
        XCTAssertEqual(reads, 1)
    }

    /// An edit moves the asset's modification date: read it again.
    func testResourceCacheRereadsAnEditedAsset() {
        let cache = ResourceCache()
        _ = cache.resources(id: "a", modifiedAt: Date(timeIntervalSince1970: 1_000), stamp: cache.stamp()) { facts(size: 1) }
        let edited = cache.resources(id: "a", modifiedAt: Date(timeIntervalSince1970: 2_000), stamp: cache.stamp()) { facts(size: 2) }
        XCTAssertEqual(edited.fileSize, 2)
    }

    /// iCloud downloads don't always produce a library change: an old read
    /// is read again even if nothing evicted it.
    func testResourceCacheRereadsAfterMaxAge() {
        let clock = TestClock()
        let cache = ResourceCache(now: { clock.now })
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: cache.stamp()) { facts() }
        var reads = 0
        clock.now += ResourceCache.maxAge - 1
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: cache.stamp()) { reads += 1; return facts() }
        XCTAssertEqual(reads, 0)
        clock.now += 2
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: cache.stamp()) { reads += 1; return facts() }
        XCTAssertEqual(reads, 1)
    }

    func testResourceCacheRereadsRemovedAssetsOnly() {
        let cache = ResourceCache()
        func read(_ ids: [String]) -> [String] {
            let stamp = cache.stamp()
            var reads: [String] = []
            for id in ids {
                _ = cache.resources(id: id, modifiedAt: nil, stamp: stamp) { reads.append(id); return facts() }
            }
            return reads
        }
        XCTAssertEqual(read(["a", "b"]), ["a", "b"])
        cache.remove(["a"])
        XCTAssertEqual(read(["a", "b"]), ["a"])
        cache.removeAll()
        XCTAssertEqual(read(["a", "b"]), ["a", "b"])
        XCTAssertEqual(read(["a", "b"]), [])
    }

    /// A fetch made before a change holds the changed asset as it was, even if
    /// its build only starts after the change (queued behind another build):
    /// nothing it reads for that asset is kept.
    func testResourceCacheKeepsNothingAFetchReadForAnAssetRemovedAfterIt() {
        let cache = ResourceCache()
        let stamp = cache.stamp()
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: stamp) { facts() }
        cache.remove(["b"])
        _ = cache.resources(id: "b", modifiedAt: nil, stamp: stamp) { facts() }
        _ = cache.resources(id: "c", modifiedAt: nil, stamp: stamp) { facts() }

        var reads: [String] = []
        let next = cache.stamp()
        for id in ["a", "b", "c"] {
            _ = cache.resources(id: id, modifiedAt: nil, stamp: next) { reads.append(id); return facts() }
        }
        XCTAssertEqual(reads, ["b"], "only the asset removed after the fetch is read again")
    }

    func testResourceCacheKeepsNothingAFetchReadAfterAClear() {
        let cache = ResourceCache()
        let stamp = cache.stamp()
        cache.removeAll()
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: stamp) { facts() }
        var reads = 0
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: cache.stamp()) { reads += 1; return facts() }
        XCTAssertEqual(reads, 1)
    }

    /// Duplicate scans and exports drop one asset at a time, thousands of
    /// times: that must never wipe the rest of the cache.
    func testResourceCacheKeepsOtherAssetsThroughManyRemovals() {
        for count in [9_999, 10_000, 10_001, 20_000] {
            for keepsStampOpen in [false, true] {
                let cache = ResourceCache()
                let ids = ["retained-a", "retained-b"]
                XCTAssertEqual(readAll(cache, ids), ids)
                let stamp = cache.stamp()
                if !keepsStampOpen { cache.release(stamp) }
                for index in 0..<count { cache.remove(["removed-\(index)"]) }
                XCTAssertEqual(readAll(cache, ids), [])
                if keepsStampOpen {
                    _ = cache.resources(id: "removed-0", modifiedAt: nil, stamp: stamp) { facts() }
                    cache.release(stamp)
                    XCTAssertEqual(readAll(cache, ["removed-0"]), ["removed-0"])
                }
            }
        }
    }

    /// Pruning removals when fetches release their stamps must keep the
    /// ones a still-open fetch needs: its stale read of "a" is not kept.
    func testResourceCachePruningKeepsRemovalsAnOpenFetchNeeds() {
        let cache = ResourceCache()
        let open = cache.stamp()
        cache.remove(["a"])
        for index in 0..<100 { cache.remove(["other-\(index)"]) }
        cache.release(cache.stamp())
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: open) { facts() }
        cache.release(open)

        var reads = 0
        _ = cache.resources(id: "a", modifiedAt: nil, stamp: cache.stamp()) { reads += 1; return facts() }
        XCTAssertEqual(reads, 1)
    }

    // MARK: Large-library report (27,000 items): no change may force a full re-read

    private func readAll(_ cache: ResourceCache, _ ids: [String]) -> [String] {
        let stamp = cache.stamp()
        defer { cache.release(stamp) }
        var reads: [String] = []
        for id in ids {
            _ = cache.resources(id: id, modifiedAt: nil, stamp: stamp) { reads.append(id); return facts() }
        }
        return reads
    }

    /// PR #27 cleared the cache on every change without per-asset detail, and
    /// on every change that did not touch the library list at all (an album
    /// edit). On an iCloud library those arrive every few seconds, so every
    /// scan read the whole library again and never finished.
    func testLibraryChangesWithoutAssetDetailKeepEveryRead() {
        let cache = ResourceCache()
        XCTAssertEqual(readAll(cache, ["a", "b", "c"]), ["a", "b", "c"])
        cache.apply(.unknown)
        cache.apply(.unaffected)
        XCTAssertEqual(readAll(cache, ["a", "b", "c"]), [])
        cache.apply(.assets(removedOrChanged: ["b"]))
        XCTAssertEqual(readAll(cache, ["a", "b", "c"]), ["b"])
    }

    func testStaleFetchCannotRepopulateRemovedResourcesForAnyChangeSubsets() {
        let ids = ["a", "b", "c"]
        for first in 0..<8 {
            for second in 0..<8 {
                let cache = ResourceCache()
                _ = readAll(cache, ids)
                let stamp = cache.stamp()
                for mask in [first, second] {
                    let changed = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
                    cache.apply(.assets(removedOrChanged: changed))
                    cache.apply(.unknown)
                    cache.apply(.unaffected)
                }
                for id in ids {
                    _ = cache.resources(id: id, modifiedAt: nil, stamp: stamp) { facts() }
                }
                cache.release(stamp)
                let invalidated = ids.indices.filter { (first | second) & (1 << $0) != 0 }.map { ids[$0] }
                XCTAssertEqual(readAll(cache, ids), invalidated)
                XCTAssertEqual(readAll(cache, ids), [])
            }
        }
    }

    /// One build with a stale-refresh budget of `limit`. Returns the ids read.
    private func refreshBuild(_ cache: ResourceCache, _ ids: [String], limit: Int) -> [String] {
        var budget = cache.staleRefreshBudget(limit)
        let stamp = cache.stamp()
        defer { cache.release(stamp) }
        var reads: [String] = []
        for id in ids {
            _ = cache.resources(id: id, modifiedAt: nil, stamp: stamp, staleRefreshes: &budget) { reads.append(id); return facts() }
        }
        return reads
    }

    /// A launch the next day finds every entry past `maxAge`. A build reuses
    /// them and re-reads only as many as its budget allows.
    func testRefreshBudgetCapsStaleReadsAndAlwaysAdmitsAMissingAsset() {
        for count in 0...8 {
            let ids = (0..<count).map { "cached-" + String($0) }
            for limit in 0...(count + 1) {
                let clock = TestClock()
                let cache = ResourceCache(now: { clock.now })
                _ = readAll(cache, ids)
                clock.now += ResourceCache.maxAge + 1
                let order = Array(ids.reversed())
                let first = refreshBuild(cache, ["missing"] + order, limit: limit)
                XCTAssertEqual(first, ["missing"] + order.prefix(limit))
                let second = refreshBuild(cache, order + ["missing"], limit: count)
                XCTAssertEqual(second, Array(order.dropFirst(limit)))
                XCTAssertEqual(refreshBuild(cache, ids + ["missing"], limit: count), [])
            }
        }
    }

    func testReadDiagnosticsDistinguishFreshMissEditedAndStale() {
        let clock = TestClock()
        let cache = ResourceCache(now: { clock.now })
        let initial = clock.now
        let edited = initial.addingTimeInterval(10)
        var budget = ResourceCache.StaleRefreshBudget.unlimited
        var causes: [ResourceCache.ReadCause] = []
        let stamp = cache.stamp()
        defer { cache.release(stamp) }

        func read(_ date: Date) {
            _ = cache.resources(
                id: "photo", modifiedAt: date, stamp: stamp, staleRefreshes: &budget,
                onRead: { causes.append($0) }
            ) { facts() }
        }

        read(initial)
        read(initial)
        read(edited)
        clock.now += ResourceCache.maxAge + 1
        read(edited)
        XCTAssertEqual(causes, [.cacheMiss, .versionChanged, .staleRefresh])
    }

    func testStaleEntriesAreRefreshedWithinTheBudgetOnly() {
        let clock = TestClock()
        let cache = ResourceCache(now: { clock.now })
        _ = readAll(cache, ["a", "b", "c"])
        clock.now += ResourceCache.maxAge + 1
        XCTAssertEqual(refreshBuild(cache, ["a", "b", "c"], limit: 2), ["a", "b"])
        // The next build refreshes the one still stale; fresh ones cost nothing.
        XCTAssertEqual(refreshBuild(cache, ["a", "b", "c"], limit: 2), ["c"])
        XCTAssertEqual(refreshBuild(cache, ["a", "b", "c"], limit: 2), [])
    }

    /// The budget goes to the oldest reads. Taken in fetch order, the first
    /// assets would take it after every expiry and the rest would never refresh.
    func testStaleRefreshGoesOldestFirstAcrossExpiries() {
        let clock = TestClock()
        let cache = ResourceCache(now: { clock.now })
        _ = readAll(cache, ["a", "b", "c"])
        clock.now += ResourceCache.maxAge + 1
        XCTAssertEqual(refreshBuild(cache, ["a", "b", "c"], limit: 1), ["a"])
        clock.now += ResourceCache.maxAge + 1
        XCTAssertEqual(refreshBuild(cache, ["a", "b", "c"], limit: 1), ["b"])
        XCTAssertEqual(refreshBuild(cache, ["a", "b", "c"], limit: 1), ["c"])
    }

    /// A new or edited asset is always read, whatever the budget.
    func testBudgetNeverHoldsBackAMissingRead() {
        let dates: [Date?] = [nil, Date(timeIntervalSince1970: 0), Date(timeIntervalSince1970: 1)]
        for limit in 0...2 {
            for original in dates {
                for latest in dates {
                    let cache = ResourceCache()
                    let stamp = cache.stamp()
                    var budget = ResourceCache.StaleRefreshBudget(remaining: limit, readAtOrBefore: .distantPast)
                    var reads = 0
                    func get(_ modificationDate: Date?) -> Int64 {
                        cache.resources(id: "photo", modifiedAt: modificationDate, stamp: stamp, staleRefreshes: &budget) {
                            reads += 1
                            return facts(size: Int64(reads))
                        }.fileSize
                    }
                    XCTAssertEqual(get(original), 1)
                    let expectedReads = original == latest ? 1 : 2
                    XCTAssertEqual(get(latest), Int64(expectedReads))
                    XCTAssertEqual(get(latest), Int64(expectedReads))
                    XCTAssertEqual(reads, expectedReads)
                    XCTAssertEqual(budget.remaining, limit)
                    cache.release(stamp)
                }
            }
        }
    }

    /// Pull-to-refresh makes entries due, without a full re-read, and each
    /// pull refreshes entries the last one did not reach.
    func testRepeatedPullsRefreshNewEntries() {
        let clock = TestClock()
        let cache = ResourceCache(now: { clock.now })
        _ = readAll(cache, ["a", "b"])
        clock.now += 10
        cache.markAllStale()
        XCTAssertEqual(refreshBuild(cache, ["a", "b"], limit: 1), ["a"])
        clock.now += 10
        cache.markAllStale()
        XCTAssertEqual(refreshBuild(cache, ["a", "b"], limit: 1), ["b"])
    }

    /// Nil change details mean "nothing changed" only for a whole-library
    /// baseline. With a narrow one (the first fetch was the screenshots), an
    /// edit elsewhere also gives nil, and its old thumbnail must go.
    func testLargestFirstAndAllMediaKeepFullLibraryChangeDetail() {
        let filters: [SwipeFilter] = [.allMedia, .largestFirst, .screenshots, .worstShots, .notInAnyAlbum,
                                      .specificAlbum(id: "album"), .allMediaBefore(date: .now), .notSwipedYet,
                                      .customAssetIds(["one"])]
        for filter in filters {
            let full = filter == .allMedia || filter == .largestFirst
            let effects: [(LibraryChangeEffect.Details?, LibraryChangeEffect)] = [
                (nil, full ? .unaffected : .unknown),
                (.init(isIncremental: true, removedOrChanged: ["a"]), full ? .assets(removedOrChanged: ["a"]) : .unknown),
                (.init(isIncremental: false, removedOrChanged: []), .unknown)
            ]
            for (detail, expected) in effects {
                XCTAssertEqual(LibraryChangeEffect(baselineIsFullLibrary: filter.usesFullLibraryBaseline,
                                                   details: detail), expected)
            }
        }
    }

    func testNilDetailsAreUnaffectedOnlyForAWholeLibraryBaseline() {
        let ids = ["a", "b", "c"]
        for full in [nil, false, true] {
            let noDetails = LibraryChangeEffect(baselineIsFullLibrary: full, details: nil)
            XCTAssertEqual(noDetails, full == true ? .unaffected : .unknown)
            for incremental in [true, false] {
                for mask in 0..<8 {
                    let changed = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
                    let details = LibraryChangeEffect.Details(isIncremental: incremental, removedOrChanged: changed)
                    let effect = LibraryChangeEffect(baselineIsFullLibrary: full, details: details)
                    let completeDiff = full == true && incremental
                    XCTAssertEqual(effect, completeDiff ? .assets(removedOrChanged: changed) : .unknown)
                    let cache = ResourceCache()
                    _ = readAll(cache, ids)
                    cache.apply(noDetails)
                    cache.apply(effect)
                    XCTAssertEqual(readAll(cache, ids), completeDiff ? changed : [])
                }
            }
        }
    }

    /// A build that saw as many ids as the cache holds can still leave an
    /// entry for a deleted asset: its own read of another asset was not kept.
    func testRetainOnlyDropsADeadEntryWhenTheCountsMatch() {
        let cache = ResourceCache()
        _ = readAll(cache, ["dead", "a"])
        cache.retainOnly(["a", "b"])
        XCTAssertEqual(cache.count, 1)
        XCTAssertEqual(readAll(cache, ["a"]), [])
    }

    func testRetainOnlyDropsDeletedAssets() {
        let cache = ResourceCache()
        _ = readAll(cache, ["a", "b"])
        cache.retainOnly(["a"])
        XCTAssertEqual(cache.count, 1)
        XCTAssertEqual(readAll(cache, ["a", "b"]), ["b"])
    }

    // MARK: Cache file

    private func temporaryCacheURL() -> URL {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("ResourceCacheTest-\(UUID().uuidString).plist")
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }

    /// A cold launch reuses what the last launch read.
    func testCacheFileCarriesReadsToTheNextLaunch() {
        let url = temporaryCacheURL()
        let date = Date(timeIntervalSince1970: 1_234.5678)
        let first = ResourceCache(fileURL: url)
        first.loadIfNeeded()
        let stamp = first.stamp()
        let stored = ResourceFacts(fileSize: 42, filename: "IMG_1.HEIC", isLocallyAvailable: false,
                                   hasScreenRecordingFilename: false, primaryFileSize: 40)
        _ = first.resources(id: "a", modifiedAt: date, stamp: stamp) { stored }
        first.saveIfDirty()

        let next = ResourceCache(fileURL: url)
        next.loadIfNeeded()
        var reads = 0
        let loaded = next.resources(id: "a", modifiedAt: date, stamp: next.stamp()) { reads += 1; return facts() }
        XCTAssertEqual(reads, 0)
        XCTAssertEqual(loaded, stored)
    }

    /// Permission changes clear the file too, so a later launch cannot load it.
    func testRemoveAllDeletesTheFile() {
        let url = temporaryCacheURL()
        let cache = ResourceCache(fileURL: url)
        cache.loadIfNeeded()
        _ = readAll(cache, ["a"])
        cache.saveIfDirty()
        XCTAssertTrue(FileManager.default.fileExists(atPath: url.path))
        cache.removeAll()
        XCTAssertFalse(FileManager.default.fileExists(atPath: url.path))
    }

    /// A change that lands before the first build loads the file must not be
    /// undone by the load.
    func testRemovalBeforeLoadIsNotBroughtBackByTheFile() {
        let url = temporaryCacheURL()
        let first = ResourceCache(fileURL: url)
        first.loadIfNeeded()
        _ = readAll(first, ["a", "b"])
        first.saveIfDirty()

        let next = ResourceCache(fileURL: url)
        next.apply(.assets(removedOrChanged: ["a"]))
        next.loadIfNeeded()
        XCTAssertEqual(readAll(next, ["a", "b"]), ["a"])
    }

    func testFileWithAnotherVersionIsIgnored() throws {
        let ids = ["a", "b", "c"]
        for mask in 0..<8 {
            let present = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
            let url = temporaryCacheURL()
            let first = ResourceCache(fileURL: url)
            first.loadIfNeeded()
            _ = readAll(first, present)
            first.markAllStale() // Also persist the empty fixture.
            first.saveIfDirty()
            let data = try Data(contentsOf: url)
            var stored = try XCTUnwrap(PropertyListSerialization.propertyList(from: data, format: nil) as? [String: Any])
            XCTAssertEqual(stored["version"] as? Int, ResourceCache.fileVersion)
            for version in [ResourceCache.fileVersion - 1, ResourceCache.fileVersion, ResourceCache.fileVersion + 1] {
                for format in [PropertyListSerialization.PropertyListFormat.xml, .binary] {
                    stored["version"] = version
                    try PropertyListSerialization.data(fromPropertyList: stored, format: format, options: 0).write(to: url)
                    let next = ResourceCache(fileURL: url)
                    next.loadIfNeeded()
                    XCTAssertEqual(next.count, version == ResourceCache.fileVersion ? present.count : 0)
                }
            }
        }
    }

    func testEvictedResourcesCannotBePublishedByAnInFlightSave() throws {
        let ids = ["a", "b", "c"]
        for mask in 1..<8 {
            let removed = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
            let survivors = Set(ids).subtracting(removed)
            for pruneFromLibrary in [false, true] {
                let url = temporaryCacheURL()
                let cache = ResourceCache(fileURL: url)
                cache.loadIfNeeded()
                _ = readAll(cache, ids)
                let oldStamp = cache.stamp()
                defer { cache.release(oldStamp) }
                var stages = 0
                cache.saveIfDirty { data, staging in
                    stages += 1
                    if stages == 1 {
                        if pruneFromLibrary { cache.retainOnly(survivors) } else { cache.remove(removed) }
                        // An old fetch can still finish after the removal.
                        for id in removed {
                            _ = cache.resources(id: id, modifiedAt: nil, stamp: oldStamp) { self.facts() }
                        }
                    }
                    try data.write(to: staging)
                }
                XCTAssertEqual(stages, 2)
                XCTAssertEqual(cache.count, survivors.count)
                let next = ResourceCache(fileURL: url)
                next.loadIfNeeded()
                XCTAssertEqual(readAll(next, ids), removed)
            }
        }
    }

    func testDelayedClearsRemoveOnlyFilesFromBeforeTheirPermissionReset() throws {
        let ids = ["a", "b", "c"]
        for mask in 0..<8 {
            let fresh = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
            for clearCount in 1...2 {
                for failRetry in [false, true] {
                    let url = temporaryCacheURL()
                    let cache = ResourceCache(fileURL: url)
                    cache.loadIfNeeded()
                    _ = readAll(cache, ["prior-file"])
                    cache.saveIfDirty()
                    _ = readAll(cache, ["staged"])
                    let prior = cache.stamp()
                    defer { cache.release(prior) }
                    let clears = DispatchGroup()
                    var attempts = 0
                    cache.saveIfDirty { data, staging in
                        attempts += 1
                        if attempts == 1 {
                            for offset in 1...clearCount {
                                // The writer owns fileLock. A clear must invalidate
                                // memory immediately, even while disk I/O is blocked.
                                DispatchQueue.global().async(group: clears) { cache.removeAll() }
                                let deadline = DispatchTime.now() + .seconds(5)
                                var observed = prior
                                repeat {
                                    observed = cache.stamp()
                                    cache.release(observed)
                                } while observed < prior + offset && DispatchTime.now() < deadline
                                XCTAssertEqual(observed, prior + offset)
                            }
                            XCTAssertEqual(cache.count, 0)
                            _ = cache.resources(id: "outdated-fetch", modifiedAt: nil, stamp: prior) { self.facts() }
                            XCTAssertEqual(cache.count, 0)
                            _ = self.readAll(cache, fresh)
                        } else if failRetry {
                            throw CocoaError(.fileWriteUnknown)
                        }
                        try data.write(to: staging)
                    }
                    XCTAssertEqual(clears.wait(timeout: .now() + .seconds(5)), .success)
                    XCTAssertEqual(attempts, 2)
                    let hasFreshFile = !fresh.isEmpty && !failRetry
                    XCTAssertEqual(FileManager.default.fileExists(atPath: url.path), hasFreshFile)
                    let reopened = ResourceCache(fileURL: url)
                    reopened.loadIfNeeded()
                    XCTAssertEqual(reopened.count, hasFreshFile ? fresh.count : 0)
                    if hasFreshFile { XCTAssertEqual(readAll(reopened, fresh), []) }
                    XCTAssertEqual(cache.count, fresh.count)
                    if failRetry && !fresh.isEmpty {
                        cache.saveIfDirty()
                        let retried = ResourceCache(fileURL: url)
                        retried.loadIfNeeded()
                        XCTAssertEqual(retried.count, fresh.count)
                        XCTAssertEqual(readAll(retried, fresh), [])
                    }
                }
            }
        }
    }

    func testInterruptedResourceSavesLeaveAPreviousFileAndCanRetry() throws {
        let ids = ["a", "b", "c", "d"]
        for failedStage in 0...3 {
            let url = temporaryCacheURL()
            let cache = ResourceCache(fileURL: url)
            cache.loadIfNeeded()
            _ = readAll(cache, ids)
            cache.saveIfDirty()
            let previous = try Data(contentsOf: url)
            cache.remove(["a"])
            var stages = 0
            cache.saveIfDirty { data, staging in
                try data.write(to: staging)
                stages += 1
                if stages == failedStage { throw CocoaError(.fileWriteUnknown) }
                cache.remove([ids[stages]])
            }
            XCTAssertEqual(stages, failedStage == 0 ? 3 : failedStage)
            XCTAssertEqual(try Data(contentsOf: url), previous)
            cache.saveIfDirty()
            let next = ResourceCache(fileURL: url)
            next.loadIfNeeded()
            let missing = failedStage == 0 ? ids : Array(ids.prefix(failedStage))
            XCTAssertEqual(readAll(next, ids), missing)
        }
    }

    func testUnreadableFileIsIgnored() throws {
        let url = temporaryCacheURL()
        let original = ResourceCache(fileURL: url)
        original.loadIfNeeded()
        _ = readAll(original, ["a", "b", "c"])
        original.saveIfDirty()
        let complete = try Data(contentsOf: url)
        // A binary plist needs its trailer. Even a nearly complete file must
        // recover on the next successful read and save.
        for length in [0, 1, complete.count / 2, complete.count - 1] {
            try complete.prefix(length).write(to: url)
            let cache = ResourceCache(fileURL: url)
            cache.loadIfNeeded()
            XCTAssertEqual(cache.count, 0)
            XCTAssertEqual(readAll(cache, ["a"]), ["a"])
            cache.saveIfDirty()
            let reopened = ResourceCache(fileURL: url)
            reopened.loadIfNeeded()
            XCTAssertEqual(readAll(reopened, ["a", "b", "c"]), ["b", "c"])
        }
    }

    func testReadsArrivingDuringASaveRemainDirtyForTheNextCheckpoint() {
        let ids = ["a", "b", "c"]
        for mask in 0..<8 {
            let late = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
            let url = temporaryCacheURL()
            let cache = ResourceCache(fileURL: url)
            cache.loadIfNeeded()
            _ = readAll(cache, ["original"])
            cache.saveIfDirty { data, staging in
                _ = self.readAll(cache, late)
                try data.write(to: staging)
            }
            let first = ResourceCache(fileURL: url)
            first.loadIfNeeded()
            XCTAssertEqual(readAll(first, ["original"] + late), late)
            cache.saveIfDirty()
            let next = ResourceCache(fileURL: url)
            next.loadIfNeeded()
            XCTAssertEqual(readAll(next, ["original"] + late), [])
        }
    }

    private final class TestClock: @unchecked Sendable {
        var now = Date(timeIntervalSince1970: 0)
    }

    private func facts(size: Int64 = 1_000) -> ResourceFacts {
        ResourceFacts(fileSize: size, filename: nil, isLocallyAvailable: true, hasScreenRecordingFilename: false)
    }

    private func makeTestImage() -> UIImage {
        UIGraphicsImageRenderer(size: CGSize(width: 4, height: 4)).image { context in
            UIColor.red.setFill()
            context.fill(CGRect(x: 0, y: 0, width: 4, height: 4))
        }
    }
}
