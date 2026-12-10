import AVFoundation
import Photos
import SwiftData
import XCTest
@testable import Tidybyte

/// Regression tests for the ios-cleanup-b scan (compression, Live Photos, journal).
final class IOSCleanupBScanTests: XCTestCase {

    // MARK: - Live Photo still resource

    func testStillPrefersEditedResource() {
        XCTAssertEqual(
            LivePhotosConverterViewModel.stillResourceType(available: [.photo, .fullSizePhoto, .pairedVideo]),
            .fullSizePhoto
        )
    }

    func testStillFallsBackToOriginalPhotoWhenNotEdited() {
        XCTAssertEqual(
            LivePhotosConverterViewModel.stillResourceType(available: [.photo, .pairedVideo]),
            .photo
        )
    }

    func testStillIsNilWithoutAnyStillResource() {
        XCTAssertNil(LivePhotosConverterViewModel.stillResourceType(available: [.pairedVideo]))
    }

    // MARK: - Video load failure mapping

    func testTimedOutLoadReportsTimeout() {
        guard case .videoLoadTimedOut? = VideoCompressionService.loadError(for: .timedOut) else {
            return XCTFail("A timeout must map to videoLoadTimedOut")
        }
    }

    func testFailedLoadKeepsPhotoKitDetail() {
        guard case .assetLoadFailed(let detail)? = VideoCompressionService.loadError(for: .failed("boom (PHPhotosErrorDomain 3164)")) else {
            return XCTFail("A PhotoKit error must not be folded into the timeout message")
        }
        XCTAssertEqual(detail, "boom (PHPhotosErrorDomain 3164)")
    }

    func testCancelledLoadMapsToCancelled() {
        guard case .cancelled? = VideoCompressionService.loadError(for: .cancelled) else {
            return XCTFail("A cancelled request must map to cancelled")
        }
    }

    func testLoadedAssetHasNoError() {
        let asset = AVURLAsset(url: URL(fileURLWithPath: "/dev/null"))
        XCTAssertNil(VideoCompressionService.loadError(for: .loaded(UncheckedSendableBox(asset))))
    }

    // MARK: - Stall deadline (VID-03, round 2)

    func testStallDeadlineFailsOnlyAfterLimitWithoutProgress() {
        let deadline = StallDeadline(limit: .seconds(20), startedAt: .seconds(100))
        XCTAssertEqual(deadline.remaining(at: .seconds(100)), .seconds(20))
        XCTAssertEqual(deadline.remaining(at: .seconds(115)), .seconds(5))
        XCTAssertEqual(deadline.remaining(at: .seconds(120)), .seconds(0))
    }

    func testProgressMovesStallDeadlineForward() {
        var deadline = StallDeadline(limit: .seconds(20), startedAt: .seconds(100))
        deadline.recordProgress(at: .seconds(115))
        XCTAssertEqual(deadline.remaining(at: .seconds(120)), .seconds(15))
        XCTAssertEqual(deadline.remaining(at: .seconds(134)), .seconds(1))
        XCTAssertEqual(deadline.remaining(at: .seconds(135)), .seconds(0))
    }

    func testLateOlderProgressDoesNotMoveStallDeadlineBack() {
        var deadline = StallDeadline(limit: .seconds(20), startedAt: .seconds(100))
        deadline.recordProgress(at: .seconds(130))
        deadline.recordProgress(at: .seconds(110))
        XCTAssertEqual(deadline.lastProgress, .seconds(130))
    }

    func testSlowButSteadyDownloadNeverStalls() {
        var deadline = StallDeadline(limit: .seconds(20), startedAt: .seconds(0))
        var now = Duration.zero
        for _ in 0..<50 {
            now += .seconds(15)
            deadline.recordProgress(at: now)
            XCTAssertGreaterThan(deadline.remaining(at: now), .zero, "Progress every 15 s must keep a 20 s stall limit alive")
        }
    }

    func testFractionalProgressExpiresAtTheExactDeadline() {
        let origin = Duration(secondsComponent: 9, attosecondsComponent: 123_456_789_123_456_789)
        let tick = Duration(secondsComponent: 0, attosecondsComponent: 1)
        var deadline = StallDeadline(limit: .seconds(20), startedAt: origin)
        let progress = origin + .seconds(9) + tick
        deadline.recordProgress(at: progress)
        deadline.recordProgress(at: progress - tick)
        let expiry = progress + .seconds(20)

        XCTAssertEqual(deadline.remaining(at: expiry - tick), tick)
        XCTAssertEqual(deadline.remaining(at: expiry), .zero)
        XCTAssertEqual(deadline.remaining(at: expiry + tick), .zero)
    }

    /// The stall clock must never run backwards, or a deadline could move back.
    func testStallWatcherCountsSleepFromTheLatestProgressAndFiresOnce() async {
        let origin = ContinuousClock.now
        for progress in [0, 5, 9] {
            for sleeping in [0, 6, 8, 12, 16, 17, 20, 45] {
                let instant = LockedValue(origin)
                let watch = StallWatch(limit: .seconds(20), clock: { instant.withValue { $0 } })
                // An older callback delivered last cannot move the deadline back.
                for timestamp in [progress, 0] {
                    await watch.recordProgress(at: LoadStall.now(at: origin.advanced(by: .seconds(timestamp))))
                }
                // Twelve seconds awake followed by a device-sleep interval. No
                // callbacks arrive while asleep. The continuous clock advances.
                instant.withValue { $0 = origin.advanced(by: .seconds(12 + sleeping)) }
                let expected = Duration.seconds(max(0, progress + 20 - 12 - sleeping))
                let remaining = await watch.remaining()
                XCTAssertEqual(remaining, expected)
                let sleeps = LockedValue<[Duration]>([])
                let fired = LockedValue(0)
                let task = watchForStall(watch, sleep: { duration in
                    let count = sleeps.withValue { $0.append(duration); return $0.count }
                    if count > 1 {
                        withUnsafeCurrentTask { $0?.cancel() }
                        throw CancellationError()
                    }
                    // As on wake, a timer can resume later than its deadline.
                    instant.withValue { $0 = $0.advanced(by: duration + .seconds(1)) }
                }) { fired.withValue { $0 += 1 } }
                await task.value
                let pending = sleeps.withValue { $0 }
                XCTAssertEqual(pending, expected == .zero ? [] : [expected])
                XCTAssertEqual(fired.withValue { $0 }, 1)
            }
        }
    }

    func testLoadStallClockNeverGoesBack() {
        var previous = LoadStall.now()
        for _ in 0..<1_000 {
            let current = LoadStall.now()
            XCTAssertGreaterThanOrEqual(current, previous)
            previous = current
        }
    }

    /// The lock serializes writes from concurrent queues, as the PhotoKit callbacks do.
    func testLockedValueSerializesConcurrentWrites() {
        let counter = LockedValue(0)
        DispatchQueue.concurrentPerform(iterations: 1_000) { _ in
            counter.withValue { $0 += 1 }
        }
        XCTAssertEqual(counter.withValue { $0 }, 1_000)
    }

    /// With no progress, the watch fires once its limit passes.
    func testWatchForStallFiresWhenNoProgressArrives() async {
        let fired = LockedValue(false)
        let watch = StallWatch(limit: .milliseconds(50))
        let task = watchForStall(watch) { fired.withValue { $0 = true } }
        await task.value
        XCTAssertTrue(fired.withValue { $0 })
    }

    // MARK: - Export failure mapping (round 2 item 3c)

    func testInterruptedExportMapsToForegroundMessage() {
        let error = NSError(domain: AVFoundationErrorDomain, code: AVError.Code.operationInterrupted.rawValue)
        guard case .exportInterrupted = VideoCompressionService.exportFailure(for: error) else {
            return XCTFail("-11847 must map to exportInterrupted")
        }
    }

    func testOtherExportFailureKeepsDomainAndCode() {
        let error = NSError(domain: AVFoundationErrorDomain, code: -11800)
        guard case .exportFailed(let detail) = VideoCompressionService.exportFailure(for: error) else {
            return XCTFail("Other AVFoundation errors keep the detailed export failure")
        }
        XCTAssertTrue(detail.contains("AVFoundationErrorDomain -11800"), detail)
    }

    // MARK: - Check Sizes failure mapping (PH-02, round 2 item 1)

    func testMeasureCancellationIsSilent() {
        XCTAssertEqual(PhotoCompressionViewModel.measureFailure(for: CancellationError()), .cancelled)
        XCTAssertEqual(PhotoCompressionViewModel.measureFailure(for: PhotoCompressionError.cancelled), .cancelled)
    }

    func testMeasureCannotReachTargetMeansCannotFit() {
        XCTAssertEqual(PhotoCompressionViewModel.measureFailure(for: PhotoCompressionError.cannotReachTarget), .cannotFit)
    }

    func testMeasureLoadFailureIsReportedNotCannotFit() {
        let failure = PhotoCompressionViewModel.measureFailure(for: PhotoCompressionError.imageDataLoadFailed)
        guard case .message(let text) = failure else {
            return XCTFail("A load failure must not be reported as Can't fit")
        }
        XCTAssertEqual(text, PhotoCompressionError.imageDataLoadFailed.localizedDescription)
    }

    // MARK: - Batch summary and background pause

    func testFailureSummaryOnlyWhenSomethingFailed() {
        XCTAssertNotNil(CompressionBatchRunner.failureSummary(completed: 2, failed: 1))
        XCTAssertNil(CompressionBatchRunner.failureSummary(completed: 2, failed: 0))
    }

    /// The tester's bug: after Stop the batch task is cancelled, and
    /// `deleteAssets` refused to start in it, so no original was ever deleted.
    /// The commit's delete runs through this shield.
    func testIgnoringCancellationRunsInsideACancelledTask() async throws {
        let task = Task { () -> (outer: Bool, inner: Bool) in
            withUnsafeCurrentTask { $0?.cancel() }
            let inner = try await ignoringCancellation { () -> Bool in
                try Task.checkCancellation()
                return Task.isCancelled
            }
            return (Task.isCancelled, inner)
        }
        let result = try await task.value
        XCTAssertTrue(result.outer, "the caller is cancelled")
        XCTAssertFalse(result.inner, "the shielded step is not")
    }

    /// A failure is only a failure in the foreground with no pause: work that
    /// throws while the app is off screen (no GPU there, a suspended read) runs
    /// again on return instead of landing in History as failed.
    func testAfterFailureDecisionTable() {
        // #38, #42. Check all 16 combinations against disjoint outcome predicates.
        for bits in 0..<16 {
            let stopped = bits & 1 != 0, paused = bits & 2 != 0
            let active = bits & 4 != 0, cancelled = bits & 8 != 0
            let decision = CompressionSession.afterFailure(
                userStopped: stopped, paused: paused, appActive: active, isCancellationError: cancelled
            )
            XCTAssertEqual(decision == .retry, !stopped && paused, "flags=\(bits)")
            XCTAssertEqual(decision == .later, !stopped && !paused && !active, "flags=\(bits)")
            XCTAssertEqual(decision == .fail, !stopped && !paused && active && !cancelled, "flags=\(bits)")
            XCTAssertEqual(decision == .stop, stopped || (!paused && active && cancelled), "flags=\(bits)")
        }
    }

    @MainActor
    func testOnlyLiveExpiredBatchesCountAsInterruptedAndStopRemainsExplicit() {
        let previous = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = previous }
        for endedMask in 0..<4 {
            for expiredMask in 0..<4 {
                let sessions = (0..<2).map { _ in CompressionSession.begin(title: "Test batch", total: 1) }
                for (index, session) in sessions.enumerated() {
                    let bit = 1 << index
                    if endedMask & bit != 0 { session.end() }
                    if expiredMask & bit != 0 {
                        session.backgroundTimeEnded()
                        session.backgroundTimeEnded()
                    }
                    let paused = endedMask & bit == 0 && expiredMask & bit != 0
                    XCTAssertEqual(session.afterFailure(userStopped: false, error: CocoaError(.fileReadUnknown)),
                                   paused ? .retry : .fail)
                    XCTAssertEqual(session.afterFailure(userStopped: true, error: CancellationError()), .stop)
                }
                XCTAssertEqual(CompressionSession.isInterrupted, expiredMask & ~endedMask != 0)
                for session in sessions { session.end() }
                XCTAssertFalse(CompressionSession.isInterrupted)
            }
        }
    }

    /// A copy the user later deleted frees its original for a new run; a live
    /// copy blocks a second compression or Live Photo conversion.
    func testIdsWithLiveCopy() {
        let settled = [("a", "copyA"), ("b", "copyB"), ("c", "copyC")]
        XCTAssertEqual(
            CompressionJournal.idsWithLiveCopy(settled: settled, liveCopies: ["copyA", "copyC", "other"]),
            ["a", "c"]
        )
        XCTAssertEqual(CompressionJournal.idsWithLiveCopy(settled: settled, liveCopies: []), [])
    }

    // MARK: - Journal reconcile library gate

    /// Without Photos access the rows must stay pending. This test never reaches
    /// PhotoKit: the gate returns before any library lookup. The settle path with
    /// access is covered by MediaLibraryStatsTests, which passes `.authorized`.
    @MainActor
    func testReconcileLeavesRowsPendingWithoutLibraryAccess() async throws {
        let schema = Schema([CompressionRecord.self])
        let config = ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        // Keep the container alive for the whole test: a temporary container
        // can be released under its main context.
        let container = try ModelContainer(for: schema, configurations: [config])
        let context = container.mainContext
        let records = try [false, true].map { hasCopy in
            let row = try CompressionJournal.beginPending(modelContext: context, mediaType: .video,
                assetId: "original-\(hasCopy)", originalSize: 1_000, compressedSize: 0, exportPreset: "720p")
            if hasCopy { row.replacementAssetLocalIdentifier = "copy" }
            return row
        }
        try context.save()
        for status in [PHAuthorizationStatus.limited, .denied, .notDetermined, .restricted] {
            await CompressionJournal.reconcile(modelContext: context, authorization: status, existingIds: { _ in
                XCTFail("Incomplete access must never be used to decide which assets exist")
                return []
            }, removeAssets: { _ in
                XCTFail("Incomplete access must never lead to a removal")
                return []
            })
            let persisted = try ModelContext(container).fetch(FetchDescriptor<CompressionRecord>())
            XCTAssertEqual(persisted.count, records.count)
            XCTAssertTrue(persisted.allSatisfy { $0.outcome == "pending" })
            XCTAssertEqual(Set(persisted.compactMap(\.replacementAssetLocalIdentifier)), ["copy"])
        }
        withExtendedLifetime(container) {}
    }

    func testReconcileReadsLibraryOnlyWithAccess() {
        XCTAssertTrue(CompressionJournal.canReadLibrary(.authorized))
        // Limited access hides unselected originals, so it must not settle rows.
        XCTAssertFalse(CompressionJournal.canReadLibrary(.limited))
        XCTAssertFalse(CompressionJournal.canReadLibrary(.denied))
        XCTAssertFalse(CompressionJournal.canReadLibrary(.restricted))
        XCTAssertFalse(CompressionJournal.canReadLibrary(.notDetermined))
    }
}
