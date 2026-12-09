import XCTest
@testable import Tidybyte

/// The pieces that keep a long scan of a large library alive: throttled
/// checkpoints, resuming after the library changed, bounded duplicate
/// comparison, saved perceptual hashes and crash-loop protection.
@MainActor
final class ScanResilienceTests: XCTestCase {
    func testCheckpointThrottleWritesOncePerInterval() {
        var throttle = CheckpointThrottle(minInterval: .seconds(5))
        let start = ContinuousClock.now
        XCTAssertTrue(throttle.shouldWrite(now: start))
        XCTAssertFalse(throttle.shouldWrite(now: start + .seconds(1)))
        XCTAssertFalse(throttle.shouldWrite(now: start + .seconds(4)))
        XCTAssertTrue(throttle.shouldWrite(now: start + .seconds(6)))
        XCTAssertFalse(throttle.shouldWrite(now: start + .seconds(7)))
        throttle.reset()
        XCTAssertTrue(throttle.shouldWrite(now: start + .seconds(7)))
    }

    func testResumeKeepsWhatTheCheckpointFinishedAfterPhotosAreAddedOrRemoved() {
        let saved = ["a", "b", "c", "d", "e"]
        let processed = ScanResume.processedIds(in: saved, cursor: 3)
        XCTAssertEqual(processed, ["a", "b", "c"])
        // A photo inserted before the cursor is still scanned.
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: ["aa", "a", "b", "c", "d"], processed: processed), 0)
        // A removed photo does not stop the finished prefix.
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: ["a", "c", "d"], processed: processed), 2)
        XCTAssertEqual(ScanResume.leadingProcessedCount(in: saved, processed: []), 0)
    }

    func testVersionedCheckpointPlansAllThreeScansToRevisitChangedAssets() {
        let t = Date(timeIntervalSince1970: 1_000)
        let changed = t.addingTimeInterval(60)
        let savedIds = ["edited-match", "edited-miss", "became-dated", "kept", "known-undated", "gone", "not-processed"]
        let current = resumeSummaries([
            ("edited-match", changed), ("edited-miss", changed), ("became-dated", t),
            ("kept", t), ("known-undated", nil), ("not-processed", t), ("new", nil)
        ])
        let reusable = ScanResume.reusableIds(
            in: savedIds, cursor: 6, modificationDates: [t, t, nil, t, nil, t, t], current: current
        ) {
            XCTFail("Current checkpoints should not build a legacy result lookup")
            return [:]
        }
        XCTAssertEqual(reusable, ["kept", "known-undated"])

        let list = Array(current.values)
        let blurry = BlurryScanPlan.make(photos: list, finished: reusable)
        let categories = CategoryScanPlan.make(photos: list, finished: reusable)
        let expected: Set<String> = ["edited-match", "edited-miss", "became-dated", "not-processed", "new"]
        XCTAssertEqual(Set(blurry.photos[blurry.resumeIndex..<blurry.cutIndex].map(\.id)), expected)
        XCTAssertEqual(Set(categories.photos[categories.resumeIndex..<categories.cutIndex].map(\.id)), expected)

        let textIds = TextPhotoScan.scanOrder(list).map(\.id)
        let window = TextPhotoScan.window(candidateIds: textIds, processed: reusable)
        XCTAssertEqual(Set(TextPhotoScan.windowIds(in: textIds, processed: reusable, stopIndex: window.stopIndex)), expected)
    }

    func testLegacyCheckpointReusesOnlyResultsWithAnUnchangedKnownVersion() {
        let t = Date(timeIntervalSince1970: 1_000)
        let ids = ["known-undated", "unknown-undated", "known-dated", "edited", "after-cursor"]
        let current = resumeSummaries([
            ("known-undated", nil), ("unknown-undated", nil), ("known-dated", t),
            ("edited", t.addingTimeInterval(60)), ("after-cursor", nil)
        ])
        let savedResults: [String: Date?] = ["known-undated": nil, "known-dated": t, "edited": t, "after-cursor": nil]
        let missingOrInvalid: [[Date?]?] = [nil, [nil]]
        for dates in missingOrInvalid {
            let reusable = ScanResume.reusableIds(
                in: ids, cursor: 4, modificationDates: dates, current: current, legacyResultDates: { savedResults }
            )
            XCTAssertEqual(reusable, ["known-undated", "known-dated"])
        }
    }

    private func resumeSummaries(_ dates: [(String, Date?)]) -> [String: AssetSummary] {
        Dictionary(uniqueKeysWithValues: dates.map { id, date in
            (id, AssetSummary(
                id: id, mediaType: .photo, creationDate: nil, modificationDate: date,
                pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
                isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                isScreenshot: false, isLocallyAvailable: true
            ))
        })
    }

    func testCorruptCheckpointCursorResumesNothing() {
        XCTAssertFalse(ScanResume.isUsable(cursor: 9, listCount: 5))
        XCTAssertFalse(ScanResume.isUsable(cursor: -1, listCount: 5))
        XCTAssertTrue(ScanResume.isUsable(cursor: 5, listCount: 5))
        XCTAssertEqual(ScanResume.processedIds(in: ["a"], cursor: 4), [])
    }

    func testLibraryChangeDropsOnlyDeletedOrEditedResults() {
        let date = Date(timeIntervalSince1970: 1000)
        let items: [(id: String, modified: Date?)] = [("kept", date), ("edited", date), ("gone", date), ("undated", nil)]
        let kept = ScanResume.keepingUnchanged(items, id: { $0.id }, modified: { $0.modified }, current: { id -> (exists: Bool, modified: Date?) in
            if id == "kept" { return (true, date) }
            if id == "edited" { return (true, date.addingTimeInterval(60)) }
            if id == "undated" { return (true, nil) }
            return (false, nil)
        })
        XCTAssertEqual(kept.map { $0.id }, ["kept", "undated"])
    }

    func testBoundedCacheEvictsTheLeastRecentlyUsed() {
        var cache = BoundedCache<String, Int>(capacity: 2)
        cache.insert(1, for: "a")
        cache.insert(2, for: "b")
        XCTAssertEqual(cache.value(for: "a"), 1)
        cache.insert(3, for: "c")
        XCTAssertNil(cache.value(for: "b"))
        XCTAssertEqual(cache.value(for: "a"), 1)
        XCTAssertEqual(cache.value(for: "c"), 3)
        XCTAssertEqual(cache.count, 2)
    }

    func testNeighborLimitLeavesSmallScansAloneAndKeepsTheClosestHashes() {
        XCTAssertEqual(NeighborLimit.prioritized([5, 3, 9], limit: 5) { $0 }, [5, 3, 9])
        let rank = [3: 1, 5: 1, 7: 2, 9: 3]
        XCTAssertEqual(NeighborLimit.prioritized([9, 5, 3, 7], limit: 2) { rank[$0] ?? 64 }, [3, 5])
        // No information to rank by: the earliest in scan order are kept.
        XCTAssertEqual(NeighborLimit.prioritized([4, 2, 1, 3], limit: 2) { _ in 64 }, [1, 2])
    }

    func testPerceptualHashesSurviveARelaunchOnlyWhileThePhotoIsUnchanged() async throws {
        let url = URL.temporaryDirectory.appending(path: "hashes-\(UUID().uuidString)/store.json")
        defer { try? FileManager.default.removeItem(at: url.deletingLastPathComponent()) }
        let modified = Date(timeIntervalSinceReferenceDate: 1000.5)
        var store = PerceptualHashStore()
        store.record(.max, for: "kept", modified: modified)
        store.record(0, for: "unreadable", modified: modified)
        store.record(7, for: "deleted", modified: nil)
        store.keeping(["kept", "unreadable"]).save(to: url)
        await PerceptualHashStore.flush()

        let loaded = PerceptualHashStore.load(from: url)
        XCTAssertEqual(loaded.hash(for: "kept", modified: modified), .max)
        XCTAssertNil(loaded.hash(for: "kept", modified: modified.addingTimeInterval(5)), "an edit makes the hash stale")
        XCTAssertNil(loaded.hash(for: "unreadable", modified: modified), "a zero hash carries no information")
        XCTAssertNil(loaded.hash(for: "deleted", modified: nil))
        XCTAssertTrue(PerceptualHashStore.load(from: url.appendingPathExtension("missing")).entries.isEmpty)
    }

    func testRepeatedInterruptionsStopAutomaticResume() throws {
        let defaults = try XCTUnwrap(UserDefaults(suiteName: "ScanResilienceTests-\(UUID().uuidString)"))
        let guardian = ScanInterruptionGuard(tool: "t", defaults: defaults, enabled: true)
        XCTAssertTrue(guardian.shouldAutoResume)
        guardian.scanStarted()
        XCTAssertTrue(guardian.shouldAutoResume, "one interrupted run is retried")
        guardian.scanStarted()
        XCTAssertFalse(guardian.shouldAutoResume, "two in a row are not")
        guardian.scanEnded()
        XCTAssertTrue(guardian.shouldAutoResume)

        let disabled = ScanInterruptionGuard(tool: "t", defaults: defaults, enabled: false)
        disabled.scanStarted()
        disabled.scanStarted()
        disabled.scanStarted()
        XCTAssertTrue(disabled.shouldAutoResume)
    }

    // MARK: - Pacing and pause

    func testPacingSlowsOrHaltsByTheMostSevereReason() {
        XCTAssertEqual(ScanPacing.level(thermal: .nominal, lowPowerMode: false, memoryPressure: false), .normal)
        XCTAssertEqual(ScanPacing.level(thermal: .fair, lowPowerMode: false, memoryPressure: false), .normal)
        XCTAssertEqual(ScanPacing.level(thermal: .fair, lowPowerMode: true, memoryPressure: false),
                       .slowed(.lowPower, delay: ScanPacing.lowPowerDelay))
        XCTAssertEqual(ScanPacing.level(thermal: .nominal, lowPowerMode: true, memoryPressure: true),
                       .slowed(.memory, delay: ScanPacing.memoryDelay))
        XCTAssertEqual(ScanPacing.level(thermal: .serious, lowPowerMode: true, memoryPressure: true),
                       .slowed(.thermal, delay: ScanPacing.thermalDelay))
        XCTAssertEqual(ScanPacing.level(thermal: .critical, lowPowerMode: false, memoryPressure: false),
                       .halted(.thermal))
        XCTAssertNil(ScanPacing.Level.normal.reason)
        XCTAssertEqual(ScanPacing.Level.halted(.thermal).reason, .thermal)
    }

    func testPausedScanWaitsUntilResumed() async throws {
        let runner = ScanRunner()
        var steps = 0
        runner.start { _ in
            for _ in 0..<3 {
                await runner.pace()
                steps += 1
            }
        }
        runner.pause()
        XCTAssertTrue(runner.isPaused)
        for _ in 0..<5 { await Task.yield() }
        XCTAssertEqual(steps, 0, "a paused scan does no work")

        runner.resume()
        XCTAssertFalse(runner.isPaused)
        for _ in 0..<500 where runner.isRunning { try await Task.sleep(for: .milliseconds(10)) }
        XCTAssertEqual(steps, 3)
        XCTAssertFalse(runner.isRunning)
    }

    func testPausedScanCanBeCancelled() async throws {
        let runner = ScanRunner()
        runner.start { _ in await runner.pace() }
        runner.pause()
        for _ in 0..<5 { await Task.yield() }

        XCTAssertTrue(runner.cancel())
        XCTAssertFalse(runner.isPaused, "a cancelled scan is not left paused")
        XCTAssertFalse(runner.isRunning)
    }

    func testPauseDoesNothingWithoutAScan() {
        let runner = ScanRunner()
        runner.pause()
        XCTAssertFalse(runner.isPaused)
        runner.togglePause()
        XCTAssertFalse(runner.isPaused)
    }

    // MARK: - Scan windows

    func testSmallAndShortRemainingStretchesAreScannedInOneRun() {
        XCTAssertNil(ScanWindow.budget(remaining: 0))
        XCTAssertNil(ScanWindow.budget(remaining: 1_000))
        XCTAssertNil(ScanWindow.budget(remaining: ScanWindow.minimumRemaining))
    }

    func testALargeRemainingStretchIsScannedInWindows() {
        XCTAssertEqual(ScanWindow.budget(remaining: ScanWindow.minimumRemaining + 1), ScanWindow.windowSize)
        XCTAssertEqual(ScanWindow.budget(remaining: 25_000), ScanWindow.windowSize)
    }

    func testTheLastRunTakesTheShortRemainder() {
        // Walk a library down window by window: once the rest is short, one run takes it all.
        var remaining = 9_000
        var windows = 0
        while let budget = ScanWindow.budget(remaining: remaining) {
            remaining -= budget
            windows += 1
        }
        XCTAssertEqual(windows, 7)
        XCTAssertEqual(remaining, 2_000)
        XCTAssertLessThanOrEqual(remaining, ScanWindow.minimumRemaining)
    }

    func testCutIndexCountsOnlyPhotosNotYetProcessed() {
        let ids = ["a", "b", "c", "d", "e", "f"]
        XCTAssertEqual(ScanWindow.cutIndex(in: ids, skipping: [], budget: 3), 3)
        XCTAssertEqual(ScanWindow.cutIndex(in: ids, skipping: ["a", "b"], budget: 3), 5)
        XCTAssertEqual(ScanWindow.cutIndex(in: ids, skipping: ["b", "d"], budget: 2), 3)
    }

    func testCutIndexIsTheWholeListWithoutABudgetOrWhenItIsNotReached() {
        let ids = ["a", "b", "c"]
        XCTAssertEqual(ScanWindow.cutIndex(in: ids, skipping: [], budget: nil), 3)
        XCTAssertEqual(ScanWindow.cutIndex(in: ids, skipping: ["a"], budget: 5), 3)
        XCTAssertEqual(ScanWindow.cutIndex(in: [], skipping: [], budget: 1), 0)
    }
}
