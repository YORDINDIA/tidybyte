import XCTest
@testable import Tidybyte

/// Regression tests for the cleanup audit (ios-cleanup-a): Bursts selection
/// invariants, the shared scan runner, and the shared delete pipeline.
/// Call counter for the fetch stub. An actor, because the stub runs off the
/// main actor (the view model's fetch task is nonisolated).
actor FetchCounter {
    private(set) var count = 0
    func increment() { count += 1 }
}

@MainActor
final class IOSCleanupAScanTests: XCTestCase {

    private func makeAsset(
        id: String,
        fileSize: Int64 = 8_000_000,
        isFavorite: Bool = false,
        creationDate: Date? = Date(timeIntervalSince1970: 1_700_000_000)
    ) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: creationDate,
            modificationDate: creationDate,
            pixelWidth: 4032,
            pixelHeight: 3024,
            duration: 0,
            fileSize: fileSize,
            filename: "\(id).jpg",
            isFavorite: isFavorite,
            isBurst: true,
            burstIdentifier: "burst",
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }

    func testCheckpointResumesOnlyWhileTheSameScreenCanStillAcceptIt() async {
        for eligibleBefore in [false, true] {
            for eligibleAfter in [false, true] {
                for exists in [false, true] {
                    for cancellation in 0..<3 { // never, before lookup, during lookup
                        for startOtherScan in [false, true] {
                            let task = Task { @MainActor in
                                let runner = ScanRunner()
                                let (events, continuation) = AsyncStream<Void>.makeStream()
                                defer {
                                    continuation.finish()
                                    runner.cancel()
                                }
                                var eligible = eligibleBefore, reads = 0, resumes = 0
                                if cancellation == 1 { withUnsafeCurrentTask { $0?.cancel() } }
                                let resumed = await runner.resumeCheckpointIfAvailable(while: { eligible }, load: {
                                    reads += 1
                                    eligible = eligibleAfter
                                    if startOtherScan { runner.start { _ in for await _ in events {} } }
                                    if cancellation == 2 { withUnsafeCurrentTask { $0?.cancel() } }
                                    return exists
                                }, resume: { resumes += 1 })
                                let expected = eligibleBefore && eligibleAfter && exists && cancellation == 0 && !startOtherScan
                                XCTAssertEqual(reads, eligibleBefore && cancellation != 1 ? 1 : 0)
                                XCTAssertEqual(resumes, expected ? 1 : 0)
                                XCTAssertEqual(resumed, expected)
                            }
                            await task.value
                        }
                    }
                }
            }
        }
    }

    // MARK: - Bursts: keeper is never marked (BURST-01)

    /// A refresh can move a group's keeper onto a frame the user had already
    /// marked (for example, after a favorite in Photos). The new keeper must
    /// not stay in the deletion set.
    func testMergedSelectionDropsKeeperThatRefreshPromoted() {
        let group = BurstGroup(
            id: "g",
            assets: [makeAsset(id: "A"), makeAsset(id: "B"), makeAsset(id: "C")],
            bestAssetId: "C"
        )
        let merged = BurstCleanerViewModel.mergedSelection(
            oldSelection: ["B", "C"],
            survivingIds: ["A", "B", "C"],
            touchedGroups: ["g"],
            groups: [group]
        )
        XCTAssertEqual(merged, ["B"])
    }

    func testMergedSelectionNeverIncludesKeeperForUntouchedGroup() {
        let group = BurstGroup(
            id: "g",
            assets: [makeAsset(id: "A"), makeAsset(id: "B"), makeAsset(id: "C")],
            bestAssetId: "C"
        )
        let merged = BurstCleanerViewModel.mergedSelection(
            oldSelection: ["C"],
            survivingIds: ["A", "B", "C"],
            touchedGroups: [],
            groups: [group]
        )
        XCTAssertFalse(merged.contains("C"))
        XCTAssertEqual(merged, ["A", "B"])
    }

    func testAutoCleanArmedIdsSkipsKeeperInTouchedGroup() {
        let group = BurstGroup(
            id: "g",
            assets: [makeAsset(id: "A"), makeAsset(id: "B")],
            bestAssetId: "B"
        )
        let armed = BurstCleanerViewModel.autoCleanArmedIds(
            groups: [group],
            touchedGroups: ["g"],
            selection: ["A", "B"]
        )
        XCTAssertEqual(armed, ["A"])
    }

    // MARK: - Bursts: deterministic group order

    func testRebuildGroupsOrdersEqualSizeBurstsByIdentifier() {
        let ids = ["zeta", "alpha", "mid"]
        for shape in 0..<64 {
            let counts = [shape % 4, shape / 4 % 4, shape / 16]
            let rows = ids.indices.map { i in
                (ids[i], (0..<counts[i]).map { makeAsset(id: "\(ids[i])-\($0)") })
            }
            let expected = (1...3).reversed().flatMap { size in
                ids.indices.filter { counts[$0] == size }.map { ids[$0] }.sorted()
            }
            for start in rows.indices {
                let rotated = rows.indices.map { rows[($0 + start) % rows.count] }
                let actual = BurstSelectionPolicy.rebuildGroups(from: Dictionary(uniqueKeysWithValues: rotated))
                XCTAssertEqual(actual.map(\.id), expected)
            }
        }
    }

    // MARK: - Bursts: one fetch at a time

    func testSharedFetchCounterCountsEveryIndependentBurstLoadAcrossConcurrentWaves() async {
        for width in [1, 8, 32, 64] {
            let counter = FetchCounter()
            let asset = makeAsset(id: "fixture")
            let models = (0..<width).map { index in
                BurstCleanerViewModel(fetchBursts: {
                    await counter.increment()
                    return ["burst-\(index)": [asset]]
                })
            }
            // Every independent model fetches once. Revisiting a loaded model
            // does no work, and each subsequent explicit refresh fetches again.
            for wave in 0..<4 {
                await withTaskGroup(of: Void.self) { tasks in
                    for model in models {
                        tasks.addTask {
                            if wave < 2 { await model.loadIfNeeded() } else { await model.refresh() }
                        }
                    }
                }
                let actual = await counter.count
                XCTAssertEqual(actual, width * max(1, wave))
                for (index, model) in models.enumerated() {
                    XCTAssertEqual(model.groups.map(\.id), ["burst-\(index)"])
                }
            }
        }
    }

    func testOverlappingLoadAndRefreshRunOneFetch() async {
        let counter = FetchCounter()
        let assets = [makeAsset(id: "a"), makeAsset(id: "b")]
        let viewModel = BurstCleanerViewModel(fetchBursts: {
            await counter.increment()
            try? await Task.sleep(nanoseconds: 50_000_000)
            return ["burst": assets]
        })
        async let load: Void = viewModel.load()
        async let refresh: Void = viewModel.refresh()
        _ = await (load, refresh)
        let fetches = await counter.count
        XCTAssertEqual(fetches, 1)
        XCTAssertEqual(viewModel.groups.map(\.id), ["burst"])
        XCTAssertFalse(viewModel.isLoading)
    }

    // MARK: - Duplicates and Similar: items vanish during review

    func testOnlyCurrentLibraryEpochCanFinishDuplicateScansAndSimilarAlwaysPublishes() {
        defer { ScanResults.resetForTesting() }
        let assets = [makeAsset(id: "a"), makeAsset(id: "b")]
        for count in 0...3 {
            for changes in 0...3 {
                let epoch = ScanResults.epoch
                let similar = SimilarPhotosViewModel()
                let duplicate = DuplicateFinderViewModel()
                similar.scanState = .scanning(0.9)
                duplicate.scanState = .scanning(0.9)
                let ids = (0..<count).map { String($0) }
                let found = ids.map { SimilarGroup(id: $0, assets: assets, bestAssetId: "a") }
                similar.groups = found
                duplicate.exactGroups = ids.map { DuplicateGroup(id: $0, assets: assets, bestAssetId: "a", type: .exact) }
                duplicate.visualGroups = ids.map { DuplicateGroup(id: $0, assets: assets, bestAssetId: "a", type: .visual) }
                for _ in 0..<changes { ScanResults.invalidate() }
                let current = changes == 0
                // Similar publishes whatever the library did: the scan reconciles its
                // groups with the library first, so a change no longer discards them.
                // The return value says whether the library moved since `epoch`.
                XCTAssertEqual(similar.finishScan(groups: found, epoch: epoch, restoringSelection: nil), current)
                XCTAssertEqual(duplicate.finishScan(epoch: epoch), current)
                XCTAssertEqual(similar.scanState, .completed)
                XCTAssertEqual(duplicate.scanState, current ? .completed : .idle)
                XCTAssertEqual(similar.groups.map(\.id), ids)
                XCTAssertEqual(duplicate.exactGroups.map(\.id), current ? ids : [])
                XCTAssertEqual(duplicate.visualGroups.map(\.id), current ? ids : [])
            }
        }
    }

    func testDuplicatePruneRemovesGoneItemsAndDropsSmallGroups() {
        let viewModel = DuplicateFinderViewModel()
        viewModel.scanState = .completed
        viewModel.exactGroups = [
            DuplicateGroup(id: "g", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "c")],
                           bestAssetId: "a", type: .exact)
        ]
        viewModel.selectedForDeletion = ["b", "c"]

        viewModel.pruneGone(["c"])
        XCTAssertEqual(viewModel.exactGroups.map { $0.assets.map(\.id) }, [["a", "b"]])
        XCTAssertEqual(viewModel.selectedForDeletion, ["b"])

        viewModel.pruneGone(["b"])
        XCTAssertTrue(viewModel.exactGroups.isEmpty, "a group with one item left is dropped")
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)
    }

    func testDuplicatePruneReElectsKeeperWhenKeeperVanishes() {
        let viewModel = DuplicateFinderViewModel()
        viewModel.scanState = .completed
        viewModel.exactGroups = [
            DuplicateGroup(id: "g", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "c")],
                           bestAssetId: "a", type: .exact)
        ]
        viewModel.selectedForDeletion = ["b", "c"]
        viewModel.pruneGone(["a"])
        XCTAssertEqual(viewModel.exactGroups.count, 1)
        XCTAssertEqual(Set(viewModel.exactGroups[0].assets.map(\.id)), ["b", "c"])
        let keeper = viewModel.exactGroups[0].bestAssetId
        XCTAssertTrue(["b", "c"].contains(keeper))
        // The re-picked keeper has no delete toggle, so it must not stay selected:
        // confirming Delete would otherwise remove every copy.
        XCTAssertFalse(viewModel.selectedForDeletion.contains(keeper))
        XCTAssertEqual(viewModel.selectedForDeletion, Set(["b", "c"]).subtracting([keeper]))
    }

    func testSimilarPruneRemovesGoneItemsAndDropsSmallGroups() {
        let viewModel = SimilarPhotosViewModel()
        viewModel.scanState = .completed
        viewModel.groups = [
            SimilarGroup(id: "g", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "c")],
                         bestAssetId: "a", qualityScores: [:], bestReason: .bestOverall)
        ]
        viewModel.selectedForDeletion = ["b", "c"]

        viewModel.pruneGone(["a"])
        XCTAssertEqual(viewModel.groups.count, 1)
        XCTAssertEqual(Set(viewModel.groups[0].assets.map(\.id)), ["b", "c"])
        XCTAssertNotEqual(viewModel.groups[0].bestAssetId, "a")
        // The re-picked keeper must not stay selected, as in the Duplicates test.
        let keeper = viewModel.groups[0].bestAssetId
        XCTAssertFalse(viewModel.selectedForDeletion.contains(keeper))
        XCTAssertEqual(viewModel.selectedForDeletion, Set(["b", "c"]).subtracting([keeper]))

        viewModel.pruneGone(["c"])
        XCTAssertTrue(viewModel.groups.isEmpty)
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)
    }

    func testSimilarResumeKeepsOnlyVisibleExplicitMarksThatAreStillSafe() {
        let ids = ["a", "b", "c", "d"]
        let assets = ids.map { makeAsset(id: $0) }
        for leftKeeper in 0..<2 {
            for rightKeeper in 2..<4 {
                let groups = [
                    SimilarGroup(id: "left", assets: Array(assets[0..<2]), bestAssetId: ids[leftKeeper]),
                    SimilarGroup(id: "right", assets: Array(assets[2..<4]), bestAssetId: ids[rightKeeper])
                ]
                for mask in 0..<16 {
                    var marked = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
                    marked.insert("no-longer-visible")
                    for visible in [groups, [groups[0]], [groups[1]], []] {
                        let restored = SimilarPhotosViewModel.selectionAfterScan(resumeSelection: marked, groups: visible)
                        let expected = Set(visible.flatMap { group in
                            group.assets.map(\.id).filter { $0 != group.bestAssetId && marked.contains($0) }
                        })
                        XCTAssertEqual(restored, expected)
                        XCTAssertEqual(SimilarPhotosViewModel.selectionAfterScan(resumeSelection: nil, groups: visible), [])
                    }
                }
            }
        }
    }

    func testSmartCategoriesMergePreservesCheckpointAssetOrder() {
        let ids = ["a", "b", "c", "d"]
        let snapshots = [ids, Array(ids.reversed()), ["c", "a"], ["a", "b", "a", "c"], []]
        for mask in 0..<16 {
            let resumed = ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }
            let newer = ids.reversed().filter { !resumed.contains($0) || $0 == "b" }
            let photos = [(resumed, PhotoCategory.documents), (Array(newer), .nature)].flatMap { keys, category in
                keys.map { CategorizedPhoto(id: $0, asset: makeAsset(id: $0), categories: [category]) }
            }
            for snapshot in snapshots {
                let merged = SmartCategoriesViewModel.orderedCategorizedPhotos(photos, assetIds: snapshot)
                let expected = ids.sorted {
                    let left = snapshot.lastIndex(of: $0) ?? Int.max
                    let right = snapshot.lastIndex(of: $1) ?? Int.max
                    return left == right ? $0 < $1 : left < right
                }
                XCTAssertEqual(merged.map(\.id), expected)
                for photo in merged {
                    XCTAssertEqual(photo.categories, [resumed.contains(photo.id) ? .documents : .nature])
                }
            }
        }
    }

    // MARK: - Large Files: a complete share clears the earlier shortfall

    func testCompleteShareClearsEarlierShortfallWarning() async throws {
        let folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(PhotoLibraryService.shareExportFolderPrefix)ios-cleanup-a-test-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let urls = ["a", "b", "c"].map { folder.appendingPathComponent("\($0).jpg") }
        for shortCount in 1..<urls.count {
            for intervening in [nil, "another operation failed"] {
                var returned = Array(urls.prefix(shortCount))
                let model = LargeFilesViewModel(shareExporter: { _, _ in (folder, returned) })
                model.assets = ["a", "b", "c"].map { makeAsset(id: $0, fileSize: 1_000_000_000) }
                model.selectedIds = ["a", "b", "c"]
                model.startShare()
                while model.isPreparingShare { await Task.yield() }
                XCTAssertEqual(model.errorMessage, LargeFilesViewModel.shareShortfallMessage(requested: 3, returned: shortCount))
                model.cleanupShareExport()
                if let intervening { model.errorMessage = intervening }
                returned = urls
                model.startShare()
                while model.isPreparingShare { await Task.yield() }
                XCTAssertEqual(model.errorMessage, intervening)
                XCTAssertNil(model.lastShareShortfall)
                model.cleanupShareExport()
            }
        }
    }

    // MARK: - Delete confirmations share one title pattern

    func testConfirmTitleUsesSingularForOneItem() {
        XCTAssertEqual(CleanupDeletion.confirmTitle(count: 1), "Delete 1 Item")
        XCTAssertEqual(CleanupDeletion.confirmTitle(count: 3), "Delete 3 Items")
    }

    // MARK: - Shared scan runner (C1/C2)

    func testScanRunnerCancelInvalidatesOldToken() async {
        let runner = ScanRunner()
        var firstToken: Int?
        runner.start { token in
            firstToken = token
            try? await Task.sleep(nanoseconds: 5_000_000_000)
        }
        await Task.yield()
        guard let firstToken else { return XCTFail("scan did not start") }
        XCTAssertTrue(runner.isCurrent(firstToken))

        runner.cancel()
        XCTAssertFalse(runner.isRunning)
        XCTAssertFalse(runner.isCurrent(firstToken))

        var applied = false
        runner.update(firstToken) { applied = true }
        XCTAssertFalse(applied, "progress from a cancelled run must be dropped")
    }

    func testScanRunnerRejectsSecondStartWhileRunning() async {
        let runner = ScanRunner()
        var starts = 0
        runner.start { _ in
            starts += 1
            try? await Task.sleep(nanoseconds: 5_000_000_000)
        }
        runner.start { _ in starts += 1 }
        await Task.yield()
        XCTAssertEqual(starts, 1)
        runner.cancel()
    }

    // MARK: - Shared delete pipeline (partial failure)

    func testDeletePartialFailureReportsOnlyRealDeletions() async {
        let outcome = await CleanupDeletion.delete(
            requestedIds: ["a", "b"],
            kind: .bursts,
            sizeById: ["a": 1, "b": 1],
            performDelete: { _ in
                throw PhotoServiceError.partialDeletion(succeededIds: ["a"], failedCount: 1)
            },
            apply: { _ in }
        )
        XCTAssertEqual(outcome.deleted, ["a"])
        XCTAssertEqual(outcome.removed, ["a"])
        XCTAssertNotNil(outcome.errorMessage)
    }

    func testCancellingDeletionRetriesReportsOnlyCompletedMutations() async {
        enum Retry: CaseIterable, Sendable { case deleted, disappeared, failed }
        let ids = ["a", "b", "untouched"]
        CleanupLedger.shared.detach()
        defer { CleanupLedger.shared.detach() }
        for first in Retry.allCases {
            for second in Retry.allCases {
                let actions = ["a": first, "b": second]
                for stop in 0...2 {
                    let visits = LockedValue<[String]>([])
                    let prefix = ids.prefix(stop)
                    let deleted = Set(prefix.filter { actions[$0] == .deleted })
                    let absent = Set(prefix.filter { actions[$0] == .disappeared }).union(["already-gone"])
                    var applied: [Set<String>] = [], counts: [Int] = []
                    let outcome = await CleanupDeletion.delete(
                        requestedIds: Set(ids).union(["already-gone"]), kind: .largeFiles, sizeById: [:],
                        performDelete: { _ in
                            try await Task {
                                if stop == 0 { withUnsafeCurrentTask { $0?.cancel() } }
                                return try await PhotoLibraryService.retryDeletions(present: Set(ids), alreadyAbsent: ["already-gone"]) { id in
                                    visits.withValue { $0.append(id) }
                                    if id == prefix.last {
                                        withUnsafeCurrentTask { $0?.cancel() }
                                    }
                                    switch actions[id] {
                                    case .deleted: return true
                                    case .failed: throw CocoaError(.fileWriteUnknown)
                                    default: return false
                                    }
                                }
                            }.value
                        }, apply: { applied.append($0) }, recordDeleted: { counts.append($0) })
                    XCTAssertEqual(visits.withValue { $0 }, Array(prefix))
                    XCTAssertEqual(outcome.deleted, deleted)
                    XCTAssertEqual(counts, [deleted.count])
                    XCTAssertEqual(applied, deleted.isEmpty ? [] : [deleted.union(absent)])
                    XCTAssertEqual(outcome.removed, deleted.isEmpty ? [] : deleted.union(absent))
                    let failedCount = ids.count + 1 - deleted.count - absent.count
                    let expected = PhotoServiceError.partialDeletion(succeededIds: deleted, failedCount: failedCount, alreadyAbsentIds: absent)
                    XCTAssertEqual(outcome.errorMessage, deleted.isEmpty ? nil : expected.localizedDescription)
                }
            }
        }
    }

    func testDeleteCancellationIsSilent() async {
        let outcome = await CleanupDeletion.delete(
            requestedIds: ["a"],
            kind: .largeFiles,
            sizeById: ["a": 1],
            performDelete: { _ in throw CancellationError() },
            apply: { _ in XCTFail("apply must not run on cancel") }
        )
        XCTAssertTrue(outcome.deleted.isEmpty)
        XCTAssertNil(outcome.errorMessage)
    }
}
