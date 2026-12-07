import SwiftUI
import XCTest
@testable import Tidybyte

/// Regression tests for the Large Files & Bursts audit fixes
/// (LF-01, LF-02, LF-05, LF-07, LF-09, LF-10, LF-12, LF-13).
@MainActor
final class LargeFilesBurstsRegressionTests: XCTestCase {
    override func setUp() {
        super.setUp()
        AppPreferences.saveLargeFileThresholdMB(10)
    }

    func testGroupSelectionHintPredictsTheNextMarkingAction() {
        let ids = ["a", "b", "c"]
        for keeper in ids {
            for mask in 0..<8 {
                let marked = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
                var state = SelectionState(ids: marked.union(["outside"]))
                let control = GroupSelectToggle(isMarked: state.isGroupMarked(ids, keeper: keeper), action: {})
                state.toggleGroup(ids, keeper: keeper)
                let next = state.ids.intersection(ids)
                let hint = next.isEmpty
                    ? Text("Unmarks every photo in this group")
                    : Text("Marks every photo in this group for deletion, except the one to keep")
                XCTAssertEqual(control.selectionHint, hint)
                XCTAssertEqual(next, control.isMarked ? [] : Set(ids).subtracting([keeper]))
                XCTAssertTrue(state.ids.contains("outside"))
            }
        }
    }

    func testEmptyBurstPreservesThePriorStatusAfterDeletingItsLastFrame() async {
        for rest in [[], ["b"], ["b", "c"]] {
            for previous: String? in [nil, "Previous collapse", "Previous scan"] {
                for cancelled in [false, true] {
                    let model = BurstCleanerViewModel()
                    let other = makeGroup(id: "untouched", best: "k", others: ["u"])
                    model.groups = [makeGroup(id: "target", best: "a", others: rest), other]
                    model.selectedForDeletion = ["a", "u"]
                    model.statusMessage = previous
                    let removed = await model.deleteAsset(id: "a", fromGroup: "target") { ids in
                        XCTAssertEqual(ids, ["a"])
                        if cancelled { throw CancellationError() }
                        return PhotoDeletionOutcome(deletedIds: [], alreadyAbsentIds: ["a"])
                    }
                    XCTAssertEqual(removed, !cancelled)
                    let hasTarget = cancelled || rest.count > 1
                    XCTAssertEqual(model.groups.map(\.id), hasTarget ? ["target", "untouched"] : ["untouched"])
                    XCTAssertEqual(model.selectedForDeletion, cancelled ? ["a", "u"] : ["u"])
                    let expected = !cancelled && rest.count == 1
                        ? BurstCleanerViewModel.collapseNotice(burstCount: 1) : previous
                    XCTAssertEqual(model.statusMessage, expected)
                }
            }
        }
    }

    // MARK: - LF-01 / LF-02: selection preservation across refresh & delete

    func testMergedSelectionPreservesUserDeselections() {
        let group = makeGroup(id: "g1", best: "a", others: ["b", "c"])
        // The user explicitly deselected "b" (kept it); only "c" is armed.
        let merged = BurstCleanerViewModel.mergedSelection(
            oldSelection: ["c"],
            survivingIds: ["a", "b", "c"],
            touchedGroups: ["g1"],
            groups: [group]
        )
        XCTAssertEqual(merged, ["c"], "touched groups must keep exactly the user's surviving picks")
    }

    func testMergedSelectionDropsDeletedIdsAndRearmsUntouchedGroups() {
        let touched = makeGroup(id: "touched", best: "a", others: ["b", "c"])
        let untouched = makeGroup(id: "fresh", best: "x", others: ["y", "z"])
        let merged = BurstCleanerViewModel.mergedSelection(
            oldSelection: ["b", "y", "gone"], // "gone" no longer exists
            survivingIds: ["a", "b", "c", "x", "y", "z"],
            touchedGroups: ["touched"],
            groups: [touched, untouched]
        )
        // Touched group: only the user's surviving pick. Untouched group:
        // all non-best frames re-armed.
        XCTAssertEqual(merged, ["b", "y", "z"])
    }

    func testMergedSelectionExcludesBestFrame() {
        let group = makeGroup(id: "g1", best: "a", others: ["b", "c"])
        let merged = BurstCleanerViewModel.mergedSelection(
            oldSelection: ["b"],
            survivingIds: ["a", "b", "c"],
            touchedGroups: [],
            groups: [group]
        )
        XCTAssertEqual(merged, ["b", "c"], "untouched groups arm all non-best frames, never the best")
    }

    func testRefreshPreservesExactlyTheSurvivingManualKeepers() {
        // f00fb88. Vary manual choices, missing frames and traversal order independently.
        let ids = ["A", "B", "C"]
        let before = ids.map { makeGroup(id: $0, best: $0 + "1", others: [$0 + "2"]) }
        for manualMask in 0..<8 {
            let manual = Set(ids.indices.filter { manualMask & (1 << $0) != 0 }.map { ids[$0] })
            for survivorMask in 0..<8 {
                let refreshed = ids.indices.reversed().map { index in
                    let id = ids[index]
                    return makeGroup(id: id, best: id + "2", others: survivorMask & (1 << index) != 0 ? [id + "1"] : [])
                }
                let actual = BurstCleanerViewModel.preservingManualBests(in: refreshed, oldGroups: before, manuallySetBest: manual)
                XCTAssertEqual(actual.map(\.id), refreshed.map(\.id))
                for (old, new) in zip(refreshed, actual) {
                    let keep = manual.contains(old.id) && old.assets.contains { $0.id == old.id + "1" }
                    XCTAssertEqual(new.bestAssetId, keep ? old.id + "1" : old.bestAssetId)
                    XCTAssertEqual(new.assets, old.assets)
                }
            }
        }
    }

    // MARK: - LF-12: setBest preserves explicit deselection of the old best

    func testSetBestDoesNotForceInsertDeselectedOldBest() {
        let viewModel = BurstCleanerViewModel()
        let a = makeAsset(id: "a", fileSize: 8_000_000, filename: "a.jpg")
        let b = makeAsset(id: "b", fileSize: 9_000_000, filename: "b.jpg")
        viewModel.groups = [BurstGroup(id: "g1", assets: [a, b], bestAssetId: a.id)]
        viewModel.selectedForDeletion = [b.id] // user deselected "b" (kept it)

        viewModel.setBest(assetId: b.id, in: "g1")

        XCTAssertEqual(viewModel.groups.first?.bestAssetId, b.id)
        XCTAssertTrue(
            viewModel.selectedForDeletion.isEmpty,
            "the deselected old best must not be force-re-armed (LF-12)"
        )
        XCTAssertFalse(viewModel.selectedForDeletion.contains(b.id))
        XCTAssertEqual(viewModel.manuallySetBest, ["g1"])
        XCTAssertEqual(viewModel.touchedGroups, ["g1"])
    }

    func testSetBestKeepsExplicitlyArmedOldBestInDeletionSet() {
        let viewModel = BurstCleanerViewModel()
        let a = makeAsset(id: "a", fileSize: 8_000_000, filename: "a.jpg")
        let b = makeAsset(id: "b", fileSize: 9_000_000, filename: "b.jpg")
        viewModel.groups = [BurstGroup(id: "g1", assets: [a, b], bestAssetId: a.id)]
        viewModel.selectedForDeletion = [a.id] // user explicitly armed the best

        viewModel.setBest(assetId: b.id, in: "g1")

        XCTAssertEqual(viewModel.groups.first?.bestAssetId, b.id)
        XCTAssertEqual(
            viewModel.selectedForDeletion,
            [a.id],
            "an explicitly armed old best stays armed as a non-best frame"
        )
        XCTAssertFalse(viewModel.selectedForDeletion.contains(b.id))
    }

    // MARK: - LF-05: threshold label math (decimal MB -> binary file size)

    func testThresholdLabelUsesBinaryDisplayConsistentWithRows() {
        // The label is built through LargeFilesViewModel.minSizeLabel, which
        // uses the SAME byte formatter as the list rows, so the stated minimum
        // always matches how a threshold-sized file renders. (ByteCountFormatter
        // `.file` is decimal — 10,000,000 B renders "10 MB" — so the pre-fix
        // "decimal label vs binary row" mismatch was a phantom; the real win is
        // the single shared code path that makes drift impossible.)
        XCTAssertEqual(Int64(10 * 1_000_000), 10_000_000, "10 MB (decimal) must map to 10,000,000 bytes")
        let label = LargeFilesViewModel.minSizeLabel(thresholdMB: 10)
        XCTAssertEqual(label, L10n.format("Min size: %@", Int64(10_000_000).formattedFileSize))
    }

    func testThresholdBytesFollowsPersistedPreference() {
        AppPreferences.saveLargeFileThresholdMB(75)
        let viewModel = LargeFilesViewModel()
        XCTAssertEqual(viewModel.thresholdMB, 75)
        XCTAssertEqual(viewModel.thresholdBytes, 75_000_000)
    }

    // MARK: - LF-07: filteredAssets recomputes per mutation with correct ordering

    func testFilteredAssetsFollowsSortAndFilterMutations() {
        let viewModel = LargeFilesViewModel()
        viewModel.assets = [
            makeAsset(id: "b", mediaType: .photo, fileSize: 25_000_000, filename: "b.jpg"),
            makeAsset(id: "a", mediaType: .photo, fileSize: 15_000_000, filename: "a.jpg"),
            makeAsset(id: "c", mediaType: .video, fileSize: 30_000_000, filename: "c.mov")
        ]

        XCTAssertEqual(viewModel.filteredAssets.map(\.id), ["c", "b", "a"], "default sort is largest-first")

        viewModel.sortOrder = .filename
        XCTAssertEqual(viewModel.filteredAssets.map(\.id), ["a", "b", "c"])

        viewModel.mediaFilter = .videos
        XCTAssertEqual(viewModel.filteredAssets.map(\.id), ["c"])

        // Threshold change must invalidate the cache (LF-06 backing).
        AppPreferences.saveLargeFileThresholdMB(40)
        XCTAssertTrue(viewModel.filteredAssets.isEmpty, "raising the threshold must re-filter")
    }

    func testFilteredAssetsExcludesBelowThresholdAndUnknownSize() {
        let viewModel = LargeFilesViewModel()
        viewModel.assets = [
            makeAsset(id: "big", mediaType: .photo, fileSize: 50_000_000, filename: "big.jpg"),
            makeAsset(id: "small", mediaType: .photo, fileSize: 4_000_000, filename: "small.jpg"),
            makeAsset(id: "unknown", mediaType: .photo, fileSize: 0, filename: "unknown.jpg")
        ]
        XCTAssertEqual(viewModel.filteredAssets.map(\.id), ["big"])
    }

    // MARK: - LF-10: unknown-size count surfaced

    func testZeroSizeAssetsAreCountedAndExcluded() {
        let viewModel = LargeFilesViewModel()
        viewModel.assets = [
            makeAsset(id: "huge-unknown", mediaType: .video, fileSize: 0, filename: "huge.mov"),
            makeAsset(id: "known", mediaType: .photo, fileSize: 50_000_000, filename: "known.jpg")
        ]
        XCTAssertEqual(viewModel.filteredAssets.map(\.id), ["known"])
        XCTAssertEqual(viewModel.zeroSizeCount, 1)
    }

    func testZeroSizeCountResetsWhenAssetsChange() {
        let viewModel = LargeFilesViewModel()
        viewModel.assets = [
            makeAsset(id: "unknown", mediaType: .photo, fileSize: 0, filename: "unknown.jpg")
        ]
        XCTAssertEqual(viewModel.zeroSizeCount, 1)
        viewModel.assets = [
            makeAsset(id: "known", mediaType: .photo, fileSize: 50_000_000, filename: "known.jpg")
        ]
        XCTAssertEqual(viewModel.zeroSizeCount, 0)
    }

    // MARK: - LF-09: temp export folder cleanup

    func testEmptyShareExportReturnsItsFolderForCleanup() async {
        let export = await PhotoLibraryService.shared.exportAssetsForSharing(identifiers: []) { _, _ in }
        defer { try? FileManager.default.removeItem(at: export.folder) }
        XCTAssertTrue(export.urls.isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: export.folder.path))
        LargeFilesViewModel.removeExportFolder(at: export.folder)
        XCTAssertFalse(FileManager.default.fileExists(atPath: export.folder.path))
    }

    func testRemoveExportFolderIsIdempotent() {
        let folder = FileManager.default.temporaryDirectory
            .appendingPathComponent("TestShareExport-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent("media.jpg")
        try? Data("x".utf8).write(to: file)
        XCTAssertTrue(FileManager.default.fileExists(atPath: folder.path))

        LargeFilesViewModel.removeExportFolder(at: folder)
        XCTAssertFalse(FileManager.default.fileExists(atPath: folder.path))

        // Deleting an already-deleted folder must not crash (LF-09).
        LargeFilesViewModel.removeExportFolder(at: folder)
    }

    func testOrphanSweepRemovesOnlyShareExportFolders() {
        let directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("SweepTest-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }

        let orphan = directory.appendingPathComponent("ShareExport-abc", isDirectory: true)
        let unrelated = directory.appendingPathComponent("KeepMe", isDirectory: true)
        try? FileManager.default.createDirectory(at: orphan, withIntermediateDirectories: true)
        try? FileManager.default.createDirectory(at: unrelated, withIntermediateDirectories: true)

        LargeFilesViewModel.removeOrphanedShareExportFolders(in: directory)

        XCTAssertFalse(FileManager.default.fileExists(atPath: orphan.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: unrelated.path))
    }

    // MARK: - LF-13: empty burst bins are skipped

    func testRebuildGroupsSkipsEmptyBurstBins() {
        let rebuilt = BurstSelectionPolicy.rebuildGroups(from: [:])
        XCTAssertTrue(rebuilt.isEmpty)
    }

    func testRebuildGroupsSortsByCountAndPicksBest() {
        let twoFrame = BurstSelectionPolicy.rebuildGroups(from: [
            "burst-2": [
                makeAsset(id: "2a", fileSize: 8_000_000, filename: "2a.jpg", pixelWidth: 3000, pixelHeight: 2000),
                makeAsset(id: "2b", fileSize: 9_000_000, filename: "2b.jpg", pixelWidth: 4032, pixelHeight: 3024)
            ]
        ])
        XCTAssertEqual(twoFrame.count, 1)
        // No favorites: highest resolution wins.
        XCTAssertEqual(twoFrame.first?.bestAssetId, "2b")
        XCTAssertEqual(twoFrame.first?.assets.count, 2)
    }

    func testRebuildGroupsOrdersEqualCountsByIdentifier() {
        let asset = makeAsset(id: "frame", fileSize: 1, filename: "frame.jpg", pixelWidth: 100, pixelHeight: 100)
        let groups = BurstSelectionPolicy.rebuildGroups(from: ["z": [asset], "a": [asset]])
        XCTAssertEqual(groups.map(\.id), ["a", "z"])
    }

    // MARK: - Auto-Clean honors per-group curation (PR #2 finding 1)

    func testAutoCleanArmedIdsArmSuggestionsForUntouchedGroups() {
        let group = makeGroup(id: "g1", best: "a", others: ["b", "c"])
        let armed = BurstCleanerViewModel.autoCleanArmedIds(
            groups: [group],
            touchedGroups: [],
            selection: []
        )
        XCTAssertEqual(armed, ["b", "c"])
    }

    func testAutoCleanArmedIdsKeepUserDeselectionsInTouchedGroups() {
        let group = makeGroup(id: "g1", best: "a", others: ["b", "c"])
        // The user touched the group and kept "b": only "c" stays armed.
        let armed = BurstCleanerViewModel.autoCleanArmedIds(
            groups: [group],
            touchedGroups: ["g1"],
            selection: ["c"]
        )
        XCTAssertEqual(armed, ["c"], "a deselected frame must not be re-armed by Auto-Clean")
    }

    func testAutoCleanArmedIdsMixTouchedAndUntouchedGroups() {
        let touched = makeGroup(id: "touched", best: "a", others: ["b", "c"])
        let fresh = makeGroup(id: "fresh", best: "x", others: ["y", "z"])
        let armed = BurstCleanerViewModel.autoCleanArmedIds(
            groups: [touched, fresh],
            touchedGroups: ["touched"],
            selection: ["b"]
        )
        XCTAssertEqual(armed, ["b", "y", "z"])
    }

    // MARK: - Auto-Clean's confirm count matches what it deletes (PR #2 finding)

    /// The confirm button and its enable check used the suggestion set for every
    /// group, while the delete arms the user's surviving picks for a touched
    /// group — so the alert over-counted and the button could stay live for a
    /// zero-delete no-op.
    func testAutoCleanArmedCountTracksTheDeleteNotTheSuggestionSummary() {
        let viewModel = BurstCleanerViewModel()
        viewModel.groups = [makeGroup(id: "g1", best: "a", others: ["b", "c"])]
        // Untouched group: the two sets agree.
        XCTAssertEqual(viewModel.deletableCount, 2)
        XCTAssertEqual(viewModel.autoCleanArmedCount, 2)

        // The user touches the group and keeps "b": Auto-Clean now arms only
        // "c", while the passive "N removable" summary still describes the
        // untouched suggestion set.
        viewModel.toggleSelection("c")
        XCTAssertEqual(viewModel.deletableCount, 2, "the suggestion summary is not the armed set")
        XCTAssertEqual(
            viewModel.autoCleanArmedCount, 1,
            "the confirm count must match the set Auto-Clean really deletes"
        )
    }

    /// Touching a group and then clearing it leaves the armed set empty while the
    /// suggestion summary still reports two frames.
    func testAutoCleanArmedCountIsZeroAfterClearingATouchedGroup() {
        let viewModel = BurstCleanerViewModel()
        viewModel.groups = [makeGroup(id: "g1", best: "a", others: ["b", "c"])]
        viewModel.deselectAll()
        XCTAssertEqual(viewModel.deletableCount, 2)
        XCTAssertEqual(
            viewModel.autoCleanArmedCount, 0,
            "Auto-Clean must be disabled when it would delete nothing"
        )
    }

    func testBurstSelectionUsesTheLiveKeeperAndIgnoresRemovedGroupsAndFrames() {
        let ids = ["a", "b", "c"]
        let old = makeGroup(id: "g", best: "a", others: ["b", "c", "vanished"])
        for keeper in ids {
            let extras = Set(ids).subtracting([keeper])
            for mask in 0..<8 {
                let viewModel = BurstCleanerViewModel()
                viewModel.groups = [makeGroup(id: "g", best: keeper, others: ids.filter { $0 != keeper })]
                let chosen = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }).intersection(extras)
                viewModel.selectedForDeletion = chosen.union(["other"])
                viewModel.setBest(assetId: "vanished", in: "g")
                XCTAssertEqual(viewModel.groups.first?.bestAssetId, keeper)
                viewModel.toggleGroupSelection(old)
                let expected: Set<String> = chosen == extras ? [] : extras
                XCTAssertEqual(viewModel.selectedForDeletion, expected.union(["other"]))
                XCTAssertEqual(viewModel.autoCleanArmedCount, expected.count)
                viewModel.groups = []
                let surviving = viewModel.selectedForDeletion
                viewModel.toggleGroupSelection(old)
                XCTAssertEqual(viewModel.selectedForDeletion, surviving)
            }
        }
    }

    /// The confirm copy promises "Favorites are kept". Auto-Clean never suggests
    /// a favorite, but Select All is an explicit choice that arms one.
    func testAutoCleanArmedIncludesFavoriteOnlyAfterAnExplicitPick() {
        let viewModel = BurstCleanerViewModel()
        viewModel.groups = [makeGroup(id: "g1", best: "a", others: ["b", "c"], favorites: ["c"])]
        XCTAssertFalse(
            viewModel.autoCleanArmedIncludesFavorite,
            "an untouched group never arms a favorite"
        )

        viewModel.selectAllNonBest()
        XCTAssertTrue(
            viewModel.autoCleanArmedIncludesFavorite,
            "the confirm must stop promising favorites are kept once one is armed"
        )
    }

    // MARK: - LF: dropped-pick notice states the limit as a file size

    func testRepeatedBelowThresholdSelectionsPublishDistinctEventsForIdenticalMessages() async throws {
        let model = LargeFilesViewModel()
        let limit = model.thresholdBytes
        let usable = makeAsset(id: "at-limit", fileSize: limit, filename: "kept.jpg")
        let below = (0..<5).map { makeAsset(id: "small-\($0)", fileSize: limit - 1, filename: "small.jpg") }
        await model.load(fetchAssets: { below + [usable] }, readSelection: { _ in [] })
        for count in 1...below.count {
            var events = [LargeFilesViewModel.DroppedSelectionNotice]()
            for _ in 0..<4 {
                model.selectedIds = Set(below.prefix(count).map(\.id) + [usable.id, "gone"])
                await model.load(fetchAssets: { below + [usable] })
                events.append(try XCTUnwrap(model.droppedSelectionNotice))
                XCTAssertEqual(model.selectedIds, [usable.id])
            }
            XCTAssertEqual(Set(events.map(\.id)).count, events.count)
            XCTAssertEqual(Set(events.map(\.text)).count, 1)
            await model.load(fetchAssets: { below + [usable] })
            XCTAssertNil(model.droppedSelectionNotice)
        }
    }

    func testDroppedSelectionNoticeFormatsTheThresholdAsBytes() {
        // `thresholdMB` is a Double in megabytes. Formatting it without scaling
        // rendered a 10 MB slider as "10 bytes"; the notice must name the limit
        // the way the rows do.
        let notice = LargeFilesViewModel.droppedSelectionNoticeText(count: 1, thresholdMB: 10)
        XCTAssertTrue(notice.contains("10 MB"), "the notice must state the limit as a file size: \(notice)")
        XCTAssertFalse(
            notice.contains("bytes"),
            "the raw Double must never render as bytes: \(notice)"
        )
    }

    func testDroppedSelectionNoticeMatchesEverySliderValueInEveryShippedLanguage() {
        for language in AppLanguage.concreteLanguages {
            for megabytes in stride(from: 5, through: 500, by: 5) {
                let count = megabytes / 5
                let size = Formatters.fileSize(Int64(megabytes) * 1_000_000, language: language)
                let notice = LargeFilesViewModel.droppedSelectionNoticeText(
                    count: count, thresholdMB: Double(megabytes), language: language
                )
                let expected = L10n.format(
                    "%lld pick cleared: below the %@ size limit.",
                    language: language, fallback: "%lld picks cleared: below the %@ size limit.", count, size
                )
                XCTAssertEqual(notice, expected, "\(language.rawValue), \(megabytes) MB")
                XCTAssertTrue(notice.contains(size), "\(language.rawValue), \(megabytes) MB: \(notice)")
            }
        }
    }

    // MARK: - Helpers

    private func makeGroup(
        id: String,
        best: String,
        others: [String],
        favorites: Set<String> = []
    ) -> BurstGroup {
        func asset(_ assetId: String, fileSize: Int64) -> AssetSummary {
            makeAsset(
                id: assetId,
                fileSize: fileSize,
                filename: "\(assetId).jpg",
                isFavorite: favorites.contains(assetId)
            )
        }
        return BurstGroup(
            id: id,
            assets: [asset(best, fileSize: 9_000_000)] + others.map { asset($0, fileSize: 8_000_000) },
            bestAssetId: best
        )
    }

    private func makeAsset(
        id: String,
        mediaType: MediaType = .photo,
        fileSize: Int64,
        filename: String,
        pixelWidth: Int = 4032,
        pixelHeight: Int = 3024,
        isFavorite: Bool = false
    ) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: mediaType,
            creationDate: .now,
            modificationDate: .now,
            pixelWidth: pixelWidth,
            pixelHeight: pixelHeight,
            duration: mediaType == .video ? 60 : 0,
            fileSize: fileSize,
            filename: filename,
            isFavorite: isFavorite,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }
}
