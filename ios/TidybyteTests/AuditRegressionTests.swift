import XCTest
import SwiftData
import UIKit
@testable import Tidybyte

/// Regression coverage for the audit fixes. Each test names the defect it pins,
/// because every one of them was silent: the app kept running and the wrong
/// state was simply never surfaced.
@MainActor
final class AuditRegressionTests: XCTestCase {

    private var containers: [ModelContainer] = []

    override func tearDown() async throws {
        CleanupLedger.shared.detach()
        containers = []
        try await super.tearDown()
    }

    private func makeContainer(_ models: [any PersistentModel.Type]) throws -> ModelContainer {
        let schema = Schema(models)
        let container = try ModelContainer(
            for: schema,
            configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)]
        )
        containers.append(container)
        return container
    }

    private func makeSession(in container: ModelContainer) -> SwipeSessionViewModel {
        SwipeSessionViewModel(
            filter: .allMedia,
            photoService: PhotoLibraryService(),
            modelContext: container.mainContext
        )
    }

    // MARK: - F1: a hosted session's pending deletions survive external navigation

    /// The cleanup stack owns the session view model, so collapsing it
    /// (`cleanupPath.removeAll()`) destroys the model and the marked-but-
    /// uncommitted ids with it. An external request must be parked, not applied.
    func testCleanupHostedSessionParksTheRequestAndKeepsItsStack() throws {
        let container = try makeContainer([SwipeRecord.self])
        let session = makeSession(in: container)
        let navigation = AppNavigation()
        navigation.selectedTab = .cleanup
        navigation.cleanupPath = [.screenshots]
        navigation.setActiveSwipeSession(session)
        session.pendingDeletionIds = ["asset-0"]

        navigation.handle(.cleanupHome)

        XCTAssertEqual(
            navigation.cleanupPath,
            [.screenshots],
            "the stack hosting the session must not collapse under its pending deletions"
        )
        XCTAssertEqual(navigation.selectedTab, .cleanup, "a parked request does not navigate")
        XCTAssertEqual(navigation.deferredLink, .cleanupHome)
        XCTAssertTrue(session.deletionReviewRequested, "the user is routed to the review instead")
    }

    /// The parked request is not lost: once nothing is pending, it applies.
    func testParkedRequestAppliesOnceNothingIsPending() throws {
        let container = try makeContainer([SwipeRecord.self])
        let session = makeSession(in: container)
        let navigation = AppNavigation()
        navigation.selectedTab = .cleanup
        navigation.cleanupPath = [.screenshots]
        navigation.setActiveSwipeSession(session)
        session.pendingDeletionIds = ["asset-0"]

        navigation.handle(.cleanupHome)
        XCTAssertEqual(navigation.cleanupPath, [.screenshots], "still parked")

        session.pendingDeletionIds = []
        navigation.applyDeferredLinkIfPossible()

        XCTAssertEqual(navigation.cleanupPath, [], "the replay lands the original request")
        XCTAssertNil(navigation.deferredLink)
        XCTAssertEqual(navigation.selectedTab, .cleanup)
    }

    /// A session without pending deletions never blocks navigation.
    func testNavigationIsNotParkedWithoutPendingDeletions() throws {
        let container = try makeContainer([SwipeRecord.self])
        let session = makeSession(in: container)
        let navigation = AppNavigation()
        navigation.cleanupPath = [.screenshots]
        navigation.setActiveSwipeSession(session)

        navigation.handle(.cleanupHome)

        XCTAssertEqual(navigation.cleanupPath, [])
        XCTAssertNil(navigation.deferredLink)
        XCTAssertFalse(session.deletionReviewRequested)
    }

    /// A request parked from another tab has to bring the session into view.
    ///
    /// The review is presented by the session view, and a session started from a
    /// cleanup tool lives on the Cleanup tab. Parking without switching left a
    /// widget or intent tap made from Storage looking like a no-op: the request
    /// was recorded, the review was requested, and neither was on screen.
    func testAParkedRequestSwitchesToTheTabHostingTheSession() throws {
        let container = try makeContainer([SwipeRecord.self])
        let links: [DeepLink] = [.swipe, .storage, .cleanupHome, .cleanupTool(.duplicates)]
        for host: AppTab in [.swipe, .cleanup] {
            for from: AppTab in [.swipe, .cleanup, .storage, .settings] where from != host {
                for link in links {
                    let session = makeSession(in: container)
                    let navigation = AppNavigation()
                    navigation.selectedTab = host
                    navigation.cleanupPath = [.screenshots]
                    navigation.setActiveSwipeSession(session)
                    session.pendingDeletionIds = ["asset-0"]
                    navigation.selectTabManually(from)
                    navigation.handle(link)

                    XCTAssertEqual(navigation.selectedTab, host)
                    XCTAssertEqual(navigation.cleanupPath, [.screenshots])
                    XCTAssertTrue(session.deletionReviewRequested)
                    XCTAssertEqual(navigation.deferredLink, link)
                }
            }
        }
    }

    /// A manual tab tap retires both parked channels, not just the deep link.
    ///
    /// `showSwipeSession(filter:)` queues its filter in a separate one-shot
    /// channel that `SwipeHomeView` consumes on its next appearance, so leaving
    /// it behind starts a session on a filter the user never chose — minutes
    /// after they deliberately tapped another tab.
    func testAManualTabTapAlsoRetiresAQueuedSwipeFilter() throws {
        let container = try makeContainer([SwipeRecord.self])
        let session = makeSession(in: container)
        let navigation = AppNavigation()
        navigation.selectedTab = .cleanup
        navigation.setActiveSwipeSession(session)
        session.pendingDeletionIds = ["asset-0"]

        navigation.showSwipeSession(filter: .screenshots)
        XCTAssertNotNil(navigation.pendingSwipeFilter, "parked until the pending deletions resolve")

        navigation.selectTabManually(.storage)

        XCTAssertNil(navigation.pendingSwipeFilter, "the tap is the newer destination")
        XCTAssertEqual(navigation.selectedTab, .storage)
    }

    /// A selected id with no row left is counted as skipped AND reported back, so
    /// the caller can drop it. Leaving it in the selection made the toolbar claim
    /// more selected items than the list showed, and retried it every batch.
    func testABatchReportsSelectedIdsThatHaveNoRow() async throws {
        let container = try makeContainer([CompressionRecord.self])
        let ids = ["a", "b", "c"]
        let subsets = (0..<8).map { mask in
            Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
        }
        for rows in subsets {
            let index = Dictionary(uniqueKeysWithValues: ids.indices.filter { rows.contains(ids[$0]) }.map { (ids[$0], $0) })
            for selected in subsets {
                var visited: [String] = []
                let result = await CompressionBatchRunner.run(
                    title: "Test batch", selected: selected, fileSizes: [:], indexById: index,
                    alreadyCompletedIds: [], isCancelled: { false }, isSizeUnknown: { _ in false },
                    modelContext: container.mainContext,
                    handlers: .init(setState: { _, _ in }, setPhase: { _ in }),
                    execute: { id, row, _ in
                        XCTAssertEqual(ids[row], id)
                        visited.append(id)
                        return .skipped
                    }
                )
                XCTAssertEqual(visited.sorted(), selected.intersection(rows).sorted())
                XCTAssertEqual(result.idsWithoutRow, selected.subtracting(rows))
                XCTAssertEqual(result.summary.skipped, selected.count)
                XCTAssertEqual(result.summary.completed, 0)
            }
        }
    }

    /// Records a batch's calls and plays the app going off screen.
    @MainActor
    private final class OffScreenProbe {
        var calls: [String] = []
        var appActive = false
        var progress: [Int] = []
    }

    /// Runs "a" (larger, so first) and "b". "a" throws on its first try while
    /// the app is off screen; `failAgain` makes it throw on its last try too.
    /// The probe brings the app back once "a" is set aside.
    private func runOffScreenBatch(failAgain: Bool) async throws -> (CompressionBatchRunner.Result, [String], [Int]) {
        let container = try makeContainer([CompressionRecord.self])
        let probe = OffScreenProbe()
        CompressionSession.isAppActive = { probe.appActive }
        defer { CompressionSession.isAppActive = { UIApplication.shared.applicationState == .active } }
        let result = await CompressionBatchRunner.run(
            title: "Test batch",
            selected: ["a", "b"],
            fileSizes: ["a": 2_000, "b": 1_000],
            indexById: ["a": 0, "b": 1],
            alreadyCompletedIds: [],
            isCancelled: { false },
            isSizeUnknown: { _ in false },
            modelContext: container.mainContext,
            handlers: .init(setState: { _, state in
                // "a" was set aside: the app comes back before the final pass.
                if case .waiting = state { probe.appActive = true }
            }, setPhase: { phase in
                if case .savingCopies(let done, _) = phase { probe.progress.append(done) }
            }),
            execute: { id, _, _ in
                probe.calls.append(id)
                let tries = probe.calls.filter { $0 == id }.count
                if id == "a", tries == 1 || failAgain { throw NSError(domain: "test", code: 1) }
                return .skipped
            }
        )
        return (result, probe.calls, probe.progress)
    }

    func testOnlySettledItemsAdvanceBatchProgressAcrossRetriesAndStop() async {
        let previous = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = previous }
        let ids = ["a", "b", "c"]
        for mask in 0..<8 {
            let deferred = ids.enumerated().filter { mask & (1 << $0.offset) != 0 }.map(\.element)
            let passes = ids + deferred
            // Stop can arrive before any first-pass or final-pass attempt.
            let stops = (0...passes.count).flatMap { position in [(position, false), (position, true)] }
            for (stopAt, userRequestedStop) in stops {
                let session = CompressionSession.begin(title: "Test batch", total: ids.count)
                var issuedStop = false, waited = false, settled: Set<String> = []
                var attempts: [String] = [], progress: [Int] = []
                await session.processItems(ids, isCancelled: { issuedStop && userRequestedStop }, setPhase: { phase in
                    guard case let .savingCopies(done, total) = phase else {
                        return XCTFail("Unexpected phase during the copy pass")
                    }
                    XCTAssertEqual(total, ids.count)
                    XCTAssertEqual(done, settled.count)
                    XCTAssertEqual(session.done, done)
                    progress.append(done)
                }, attempt: { id, lastTry in
                    XCTAssertEqual(session.done, settled.count)
                    // A suspended operation retries immediately without advancing progress.
                    if !waited { waited = true; return .waitAndRetry }
                    if !issuedStop, attempts.count == stopAt {
                        issuedStop = true
                        // A foreground CancellationError stops an item even when the caller did not request it.
                        XCTAssertEqual(session.afterFailure(userStopped: userRequestedStop, error: CancellationError()), .stop)
                        return .stop
                    }
                    attempts.append(id)
                    if !lastTry && deferred.contains(id) { return .later }
                    XCTAssertTrue(settled.insert(id).inserted)
                    return .done
                })
                session.end()
                let expected = passes.prefix(stopAt).enumerated().filter { index, id in
                    index >= ids.count || !deferred.contains(id)
                }.map(\.element)
                XCTAssertEqual(attempts, Array(passes.prefix(stopAt)))
                XCTAssertEqual(settled, Set(expected))
                XCTAssertEqual(progress, Array(0...expected.count))
            }
        }
    }

    /// An item that fails off screen does not stall the batch: the others go
    /// on, and it runs once more at the end, with the app back.
    func testAnOffScreenFailureRunsAgainAfterTheOtherItems() async throws {
        let (result, calls, progress) = try await runOffScreenBatch(failAgain: false)
        XCTAssertEqual(calls, ["a", "b", "a"])
        XCTAssertEqual(progress, [0, 1, 2])
        XCTAssertEqual(result.summary.skipped, 2)
        XCTAssertEqual(result.summary.failed, 0, "an interruption is not a failure")
    }

    /// The final pass runs in the foreground, so a failure there counts.
    func testAFailureInTheFinalPassCounts() async throws {
        let (result, calls, progress) = try await runOffScreenBatch(failAgain: true)
        XCTAssertEqual(calls, ["a", "b", "a"])
        XCTAssertEqual(progress, [0, 1, 2])
        XCTAssertEqual(result.summary.failed, 1)
        XCTAssertEqual(result.summary.skipped, 1)
    }

    /// A request parked before the user finished the review must not replay over
    /// the destination they chose afterwards. Replaying it there would be the
    /// same navigation surprise this fix removes, just one screen later.
    func testAParkedRequestDoesNotOverrideTheUsersOwnExit() throws {
        let container = try makeContainer([SwipeRecord.self])
        let session = makeSession(in: container)
        let navigation = AppNavigation()
        navigation.selectedTab = .cleanup
        navigation.cleanupPath = [.screenshots]
        navigation.setActiveSwipeSession(session)
        session.pendingDeletionIds = ["asset-0"]

        navigation.handle(.cleanupHome)
        XCTAssertEqual(navigation.deferredLink, .cleanupHome)

        // The user commits the deletions, then taps the completion screen's
        // "Back to Swipe Home".
        session.pendingDeletionIds = []
        navigation.returnToSwipeHome()

        XCTAssertEqual(navigation.selectedTab, .swipe)
        XCTAssertNil(navigation.deferredLink, "the user's own choice supersedes the parked request")

        navigation.cleanupPath = []
        navigation.applyDeferredLinkIfPossible()
        XCTAssertEqual(navigation.selectedTab, .swipe, "nothing replays after an explicit exit")
    }

    /// Same rule for a tab tap, which bypasses `handle` entirely: the request
    /// parked behind the review must not resurface when the user later pops the
    /// cleanup stack.
    func testATabTapAlsoRetiresAParkedRequest() throws {
        let container = try makeContainer([SwipeRecord.self])
        let session = makeSession(in: container)
        let navigation = AppNavigation()
        navigation.selectedTab = .cleanup
        navigation.cleanupPath = [.screenshots]
        navigation.setActiveSwipeSession(session)
        session.pendingDeletionIds = ["asset-0"]

        navigation.handle(.storage)
        XCTAssertEqual(navigation.deferredLink, .storage)

        navigation.selectTabManually(.settings)
        XCTAssertNil(navigation.deferredLink, "a tab tap retires the parked request")
        XCTAssertEqual(navigation.selectedTab, .settings)

        session.pendingDeletionIds = []
        navigation.cleanupPath = []
        navigation.applyDeferredLinkIfPossible()
        XCTAssertEqual(navigation.selectedTab, .settings, "the tab the user picked stands")
    }

    /// A widget link, a saved deck and a tab tap all choose a destination.
    /// Enumerate their order while review holds the session open, then release it.
    func testOnlyTheMostRecentRequestedDestinationCanReplay() throws {
        enum Request: CaseIterable { case filter, cleanup, storage, activity, tab }
        let container = try makeContainer([SwipeRecord.self])
        let filter = SwipeFilter.customAssetIds(["a", "b"])
        for first in Request.allCases {
            for last in Request.allCases {
                let session = makeSession(in: container)
                let navigation = AppNavigation()
                navigation.selectedTab = .cleanup
                navigation.setActiveSwipeSession(session)
                session.pendingDeletionIds = ["a"]
                for request in [first, last] {
                    switch request {
                    case .filter: navigation.showSwipeSession(filter: filter, deckKey: "saved")
                    case .cleanup: navigation.showCleanup(tool: .screenshots)
                    case .storage: navigation.handle(.storage)
                    case .activity: navigation.handle(.activity)
                    case .tab: navigation.selectTabManually(.settings)
                    }
                }
                let trace = "\(first) then \(last)"
                let expectedLink: DeepLink? = switch last {
                case .cleanup: .cleanupTool(.screenshots)
                case .storage: .storage
                default: nil
                }
                XCTAssertEqual(navigation.deferredLink, expectedLink, trace)
                XCTAssertEqual(navigation.pendingSwipeDeckKey, last == .filter ? "saved" : nil, trace)
                XCTAssertEqual(navigation.consumePendingSwipeFilter(), last == .filter ? filter : nil, trace)
                XCTAssertNil(navigation.consumePendingSwipeFilter(), trace)
                session.pendingDeletionIds = []
                navigation.setActiveSwipeSession(nil)
                navigation.applyDeferredLinkIfPossible()
                switch last {
                case .cleanup: XCTAssertEqual(navigation.cleanupPath, [.screenshots], trace)
                case .storage: XCTAssertEqual(navigation.selectedTab, .storage, trace)
                case .activity:
                    XCTAssertEqual(navigation.selectedTab, .storage, trace)
                    XCTAssertEqual(navigation.storagePath, [.activity], trace)
                case .tab: XCTAssertEqual(navigation.selectedTab, .settings, trace)
                case .filter: break // The filter was consumed above.
                }
                XCTAssertNil(navigation.deferredLink, trace)
            }
        }
    }

    // MARK: - F2: declining "Remove Copies" must leave the swap promotable

    /// `finalizeOriginalKept(copyRemoved: false)` used to claim `finish()` and
    /// then delegate to `finalizeKeptBoth()`, which is documented as NOT
    /// consuming it. The later Try Again then failed its `guard finish()`, so
    /// the row stayed `.kept` with zero saved bytes for good and both History
    /// and lifetime-freed under-reported the compression permanently.
    func testDecliningRemoveCopiesStillAllowsTryAgainToFinalizeCompleted() throws {
        let container = try makeContainer([CompressionRecord.self])
        let context = container.mainContext
        let swap = try CompressionSwap(
            mediaType: .photo,
            assetId: "kept-then-retried",
            originalSize: 100,
            exportPreset: "720p",
            modelContext: context
        )
        swap.recordReplacement(id: "copy-1", size: 50)

        // Decline path as the alert runs it: settle kept-both, then the user
        // also declines "Remove Copies".
        swap.finalizeKeptBoth()
        swap.finalizeOriginalKept(copyRemoved: false)

        // Try Again succeeds.
        swap.finalizeCompleted(compressedSize: 50)

        let records = try context.fetch(FetchDescriptor<CompressionRecord>())
        XCTAssertEqual(records.count, 1)
        XCTAssertEqual(records.first?.outcome, CompressionOutcome.completed.rawValue)
        XCTAssertEqual(records.first?.savedBytes, 50, "the promotion must carry the saved bytes")
    }

    /// The branch that DOES consume the finish must still settle as skipped and
    /// release the live swap, so reconcile can take the row.
    func testRemovingTheCopyStillSettlesSkippedAndReleasesTheSwap() throws {
        let container = try makeContainer([CompressionRecord.self])
        let context = container.mainContext
        let swap = try CompressionSwap(
            mediaType: .photo,
            assetId: "copy-removed",
            originalSize: 100,
            exportPreset: "720p",
            modelContext: context
        )
        swap.recordReplacement(id: "copy-1", size: 50)

        swap.finalizeOriginalKept(copyRemoved: true)

        let records = try context.fetch(FetchDescriptor<CompressionRecord>())
        XCTAssertEqual(records.first?.outcome, CompressionOutcome.skipped.rawValue)
        XCTAssertNil(records.first?.replacementAssetLocalIdentifier)
        XCTAssertFalse(CompressionSwap.isLive(assetId: "copy-removed"))
    }

    // MARK: - F3: deletes in the compression tools reach the ledger

    /// A partial failure used to be thrown away: the confirmed deletions stayed
    /// in the list and no ledger row recorded them. The shared pipeline applies
    /// only what PhotoKit confirmed and logs exactly that.
    func testPartialFailureReconcilesAndRecordsOnlyConfirmedIds() async throws {
        let container = try makeContainer([CleanupActivityRecord.self, CompressionRecord.self])
        CleanupLedger.shared.attach(modelContext: container.mainContext)

        var applied: Set<String> = []
        var recorded: Int?
        let outcome = await CleanupDeletion.delete(
            requestedIds: ["gone", "ok", "blocked"],
            kind: .photoCompression,
            sizeById: ["gone": 1_000, "ok": 5_000, "blocked": 1_000],
            performDelete: { _ in
                throw PhotoServiceError.partialDeletion(
                    succeededIds: ["ok"],
                    failedCount: 1,
                    alreadyAbsentIds: ["gone"]
                )
            },
            apply: { applied = $0 },
            recordDeleted: { recorded = $0 }
        )

        XCTAssertEqual(applied, ["ok", "gone"], "confirmed and already-absent ids both leave the list")
        XCTAssertEqual(recorded, 1)
        XCTAssertNotNil(outcome.errorMessage, "a partial failure still reports itself")

        let rows = try container.mainContext.fetch(FetchDescriptor<CleanupActivityRecord>())
        XCTAssertEqual(rows.count, 1)
        XCTAssertEqual(rows.first?.kind, CleanupActivityKind.photoCompression.rawValue)
        XCTAssertEqual(rows.first?.itemCount, 1, "only the confirmed deletion is counted")
        XCTAssertEqual(rows.first?.freedBytes, 5_000)
    }

    /// The compression kinds are written by the ledger for plain per-row deletes
    /// AND folded from successful `CompressionRecord` rows. Those are different
    /// events — a whole original versus an original-minus-copy delta — so the
    /// tool's row has to sum them, not let one shadow the other.
    func testCompressionDeletesAndCompressionsAreSeparateLedgerEvents() throws {
        let activity = [
            CleanupActivityRecord(
                kind: CleanupActivityKind.photoCompression.rawValue,
                itemCount: 2,
                freedBytes: 5_000,
                recordedAt: Date(timeIntervalSince1970: 1_000)
            )
        ]
        let compressions = [
            CompressionRecord(
                assetLocalIdentifier: "compressed",
                originalSizeBytes: 1_000,
                compressedSizeBytes: 400,
                exportPreset: "720p",
                outcome: CompressionOutcome.completed.rawValue,
                // Defaults to "video"; the delete under test is a photo one.
                mediaType: CompressionMediaType.photo.rawValue
            )
        ]

        let summary = CleanupActivitySummary.build(
            events: CleanupLedger.events(activityRecords: activity, compressionRecords: compressions)
        )

        let row = summary.byTool.first { $0.kind == .photoCompression }
        XCTAssertEqual(row?.bytes, 5_600)
        XCTAssertEqual(row?.count, 3)
        XCTAssertEqual(summary.lifetimeItemCount, 3)
    }

    // MARK: - F5: a collapsed burst says so on both delete paths

    /// Deleting one frame collapses a two-frame burst, which then drops out of
    /// the list. The single-delete path did that silently while Auto-Clean
    /// announced it; both now share one notice.
    func testCollapseNoticeIsSharedAndSilentWhenNothingCollapses() {
        XCTAssertNil(BurstCleanerViewModel.collapseNotice(burstCount: 0))
        XCTAssertEqual(
            BurstCleanerViewModel.collapseNotice(burstCount: 1),
            L10n.string("1 burst cleaned down to a single photo."),
            "one collapsed burst reads as a sentence, not a counted template"
        )
        XCTAssertEqual(
            BurstCleanerViewModel.collapseNotice(burstCount: 3),
            L10n.format("%lld bursts cleaned down to single photos.", 3)
        )
    }

    // MARK: - R1: both album sheets share one empty-reason rule

    /// The two album sheets carried near-identical copies of this. The shared
    /// loader asks for a census only when the list is empty — on a non-empty
    /// list the reason cannot change what is drawn — and the answer then splits
    /// on what is actually missing under limited access.
    func testAlbumSheetLoaderOnlyAsksForACensusWhenTheListIsEmpty() async {
        var censusCalls = 0
        let populated = await AlbumSheetLoader.load(
            fetchAlbums: { [AlbumInfo(id: "a", title: "Camera", count: 3, type: .userAlbum)] },
            census: {
                censusCalls += 1
                return 0
            },
            authorizationStatus: { .authorized }
        )
        XCTAssertNil(populated.emptyReason)
        XCTAssertEqual(censusCalls, 0, "a non-empty list needs no census")

        let empty = await AlbumSheetLoader.load(
            fetchAlbums: { [] },
            census: {
                censusCalls += 1
                return 0
            },
            authorizationStatus: { .limited }
        )
        XCTAssertEqual(censusCalls, 1)
        XCTAssertEqual(
            empty.emptyReason,
            .limitedNoSelection,
            "limited access with nothing shared is a picker problem, not an album problem"
        )
    }

    /// Photos visible under limited access: the user albums are the missing
    /// part, so the card must offer Full Access and not "share more photos".
    func testAlbumSheetLoaderWithVisiblePhotosBlamesTheMissingUserAlbums() async {
        let result = await AlbumSheetLoader.load(
            fetchAlbums: { [] },
            census: { 42 },
            authorizationStatus: { .limited }
        )

        XCTAssertEqual(result.emptyReason, .limitedCannotUseAlbums)
        XCTAssertEqual(result.emptyReason?.recovery, .limitedAlbumsNeedFullAccess)
    }

    // MARK: - C1/C2: one scan at a time, and a cancelled scan cannot resurrect

    /// The two races `ScanRunner` exists to prevent: a second `start` used to
    /// launch a second run, and a cancelled run's queued progress write flipped
    /// the state back to `.scanning` with nothing behind it.
    func testCancelledScanCannotResurrectOrClobberTheNextRun() async {
        let runner = ScanRunner()
        var state: ScanState = .idle
        var firstToken: Int?
        let started = expectation(description: "first run started")
        let secondRan = expectation(description: "second run started")

        runner.start { token in
            firstToken = token
            started.fulfill()
            // Parks until cancelled; a scan in flight is a cancellable wait.
            try? await Task.sleep(for: .seconds(30))
        }
        await fulfillment(of: [started], timeout: 5)
        XCTAssertTrue(runner.isRunning)

        runner.start { _ in
            XCTFail("a second start while a run is in flight must be a no-op")
        }

        runner.cancel()
        state = .idle
        XCTAssertFalse(runner.isRunning, "cancel releases the slot immediately")

        if let staleToken = firstToken {
            runner.update(staleToken) { state = .completed }
        } else {
            XCTFail("the first run never received a token")
        }
        XCTAssertEqual(state, .idle, "a post-cancel write must be dropped (C2)")

        runner.start { _ in secondRan.fulfill() }
        await fulfillment(of: [secondRan], timeout: 5)
        // The wrapper clears the handle after `work` returns, on the main actor,
        // so poll instead of assuming a fixed number of yields is enough — a
        // fixed count is exactly the kind of timing assumption that turns a
        // regression test into a flake on a loaded CI machine.
        let released = await waitUntil(timeout: 2) { !runner.isRunning }
        XCTAssertTrue(released, "a finished run releases its own slot (C1)")
    }

    func testAwaitedScanWaitsForTheActiveScan() async {
        let runner = ScanRunner()
        let started = expectation(description: "first scan started")
        var resumeFirst: CheckedContinuation<Void, Never>?
        var events: [String] = []
        runner.start { _ in
            events.append("first started")
            await withCheckedContinuation { continuation in
                resumeFirst = continuation
                started.fulfill()
            }
            events.append("first finished")
        }
        await fulfillment(of: [started], timeout: 5)
        let refresh = Task {
            await runner.run { _ in events.append("refresh") }
        }
        await Task.yield()
        XCTAssertEqual(events, ["first started"])
        resumeFirst?.resume()
        await refresh.value
        XCTAssertEqual(events, ["first started", "first finished", "refresh"])
        XCTAssertFalse(runner.isRunning)
    }

    // MARK: - Launch offer: waiting for a dismissing cover

    /// The launch offer is triggered the instant `hasCompletedOnboarding` flips,
    /// which is while onboarding's `fullScreenCover` is still dismissing. A
    /// single snapshot check returned false on that frame and nothing
    /// re-triggered it, so the launch's only offer was dropped.
    func testTheReadinessWaitOutlastsADismissingCover() async {
        for hiddenSamples in [0, 1, 3, 7] {
            let first = await PhotoPermissionHandler.waitUntilReadyToPresent(timeout: .zero, isReady: { false })
            XCTAssertFalse(first)
            var checks = 0
            let ready = await PhotoPermissionHandler.waitUntilReadyToPresent(
                timeout: .seconds(2), pollInterval: .zero, isReady: {
                    checks += 1
                    return checks > hiddenSamples
                }
            )
            XCTAssertTrue(ready)
            XCTAssertEqual(checks, hiddenSamples + 1)
        }
    }

    func testTheReadinessWaitGivesUpInsteadOfHoldingTheTask() async {
        let start = ContinuousClock.now
        let ready = await PhotoPermissionHandler.waitUntilReadyToPresent(
            timeout: .milliseconds(60),
            pollInterval: .milliseconds(10),
            isReady: { false }
        )
        let elapsed = ContinuousClock.now - start
        XCTAssertFalse(ready, "a stuck presentation must not report ready")
        XCTAssertLessThan(elapsed, .seconds(2), "the wait is bounded, so it cannot hold a launch forever")
    }

    /// Polls `condition` on the main actor until it holds or the timeout
    /// elapses, yielding between checks so the tasks under test can run.
    private func waitUntil(
        timeout: TimeInterval,
        _ condition: @MainActor () -> Bool
    ) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            await Task.yield()
            try? await Task.sleep(for: .milliseconds(2))
        }
        return condition()
    }
}
