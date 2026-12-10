import XCTest
@testable import Tidybyte

@MainActor
final class CleanupInteractionStateTests: XCTestCase {
    /// `ScanResults` is process-wide static state: reset it per test so
    /// hardcoded generations can't leak from one test into the next and make
    /// results depend on execution order.
    override func setUp() {
        super.setUp()
        ScanResults.resetForTesting()
    }
    // #51. Old progress, completion and cancellation callbacks may arrive in any order.
    func testOnlyTheLatestRunnerCanChangeItsSession() {
        let tools: [CleanupTool] = [.blurry, .duplicates, .similar, .smartCategories, .textPhotos]
        for tool in tools {
            for first in 0..<3 {
                for second in 0..<3 {
                    let coordinator = ScanSessionCoordinator()
                    let previous = ScanRunner(), current = ScanRunner()
                    coordinator.attach(tool)
                    coordinator.didStart(previous)
                    coordinator.didStart(current)
                    coordinator.didProgress(current, progress: 0.5)
                    coordinator.detach(tool)
                    for event in [first, second] {
                        switch event {
                        case 0: coordinator.didProgress(previous, progress: 0.1)
                        case 1: coordinator.didFinish(previous)
                        default: coordinator.didCancel(previous)
                        }
                        XCTAssertFalse(coordinator.shouldPreserve(previous))
                        XCTAssertTrue(coordinator.shouldPreserve(current))
                        XCTAssertEqual(coordinator.session(for: tool)?.progress, 0.5)
                    }
                    coordinator.attach(tool)
                    coordinator.didFinish(current)
                    XCTAssertFalse(coordinator.isRunning(tool))
                    coordinator.didStart(previous)
                    XCTAssertTrue(coordinator.isRunning(tool), "A rescan on the same screen must be registered")
                }
            }
        }
    }

    func testDuplicateSetBestPreservesMultipleKeptPhotos() {
        let viewModel = DuplicateFinderViewModel()
        let first = makeAsset(id: "first")
        let second = makeAsset(id: "second")
        viewModel.exactGroups = [
            DuplicateGroup(id: "group", assets: [first, second], bestAssetId: first.id, type: .exact)
        ]
        viewModel.selectedForDeletion = [second.id]

        viewModel.setBest(assetId: second.id, in: "group")

        XCTAssertEqual(viewModel.exactGroups.first?.bestAssetId, second.id)
        XCTAssertFalse(viewModel.selectedForDeletion.contains(first.id))
        XCTAssertFalse(viewModel.selectedForDeletion.contains(second.id))
    }

    func testSimilarSetBestPreservesMultipleKeptPhotos() {
        let viewModel = SimilarPhotosViewModel()
        let first = makeAsset(id: "first")
        let second = makeAsset(id: "second")
        viewModel.groups = [
            SimilarGroup(id: "group", assets: [first, second], bestAssetId: first.id)
        ]
        viewModel.selectedForDeletion = [second.id]

        viewModel.setBest(assetId: second.id, in: "group")

        XCTAssertEqual(viewModel.groups.first?.bestAssetId, second.id)
        XCTAssertFalse(viewModel.selectedForDeletion.contains(first.id))
        XCTAssertFalse(viewModel.selectedForDeletion.contains(second.id))
    }

    /// Group Select: every photo but the keeper, favorites included, only in
    /// that group; a second tap clears it; a marked keeper is cleared too.
    func testSelectionStateToggleGroup() {
        // #45, #47. Generate all starting selections and keeper choices.
        let ids = ["a", "b", "c", "d"]
        for size in 1...ids.count {
            let group = Array(ids.prefix(size))
            for keeper in group {
                let extras = Set(group).subtracting([keeper])
                for mask in 0..<(1 << ids.count) {
                    let initial = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
                    var state = SelectionState(ids: initial)
                    let fullyMarked = !extras.isEmpty && extras.isSubset(of: initial)
                    XCTAssertEqual(state.isGroupMarked(group, keeper: keeper), fullyMarked)
                    state.toggleGroup(group, keeper: keeper)
                    XCTAssertEqual(state.ids.subtracting(group), initial.subtracting(group))
                    XCTAssertEqual(state.ids.intersection(group), fullyMarked ? [] : extras)
                }
            }
        }
    }

    /// Similar: Select marks a favorite too (Select All does not), and acts on
    /// the current group after Keep as Best moves the keeper.
    func testSimilarGroupSelectMarksFavoritesAndFollowsKeeper() {
        let viewModel = SimilarPhotosViewModel()
        let stale = SimilarGroup(id: "group", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "fav", isFavorite: true)], bestAssetId: "a")
        viewModel.groups = [stale]
        viewModel.setBest(assetId: "b", in: "group")

        viewModel.toggleGroupSelection(stale)
        XCTAssertEqual(viewModel.selectedForDeletion, ["a", "fav"])
        XCTAssertTrue(viewModel.isGroupSelected(viewModel.groups[0]))
        viewModel.toggleGroupSelection(stale)
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)
    }

    /// Bursts: Select marks every frame but the keeper and touches the group,
    /// so a refresh keeps the choice.
    func testBurstGroupSelectTouchesGroup() {
        let viewModel = BurstCleanerViewModel()
        let group = BurstGroup(id: "burst", assets: [makeAsset(id: "a"), makeAsset(id: "b"), makeAsset(id: "c")], bestAssetId: "a")
        viewModel.groups = [group]

        viewModel.toggleGroupSelection(group)
        XCTAssertEqual(viewModel.selectedForDeletion, ["b", "c"])
        XCTAssertTrue(viewModel.isGroupSelected(group))
        XCTAssertTrue(viewModel.touchedGroups.contains("burst"))
        viewModel.toggleGroupSelection(group)
        XCTAssertTrue(viewModel.selectedForDeletion.isEmpty)

        // Keep as Best moves the keeper to b; Select with the old copy marks a and c.
        viewModel.setBest(assetId: "b", in: "burst")
        viewModel.toggleGroupSelection(group)
        XCTAssertEqual(viewModel.selectedForDeletion, ["a", "c"])
    }

    func testBurstSetBestPreservesMultipleKeptPhotos() {
        let viewModel = BurstCleanerViewModel()
        let first = makeAsset(id: "first")
        let second = makeAsset(id: "second")
        viewModel.groups = [
            BurstGroup(id: "group", assets: [first, second], bestAssetId: first.id)
        ]
        viewModel.selectedForDeletion = [second.id]

        viewModel.setBest(assetId: second.id, in: "group")

        XCTAssertEqual(viewModel.groups.first?.bestAssetId, second.id)
        // LF-12: the old best is NOT force-inserted — an explicitly deselected
        // old best stays kept (only an explicitly armed one stays armed).
        XCTAssertFalse(viewModel.selectedForDeletion.contains(first.id))
        XCTAssertFalse(viewModel.selectedForDeletion.contains(second.id))
    }

    /// One selection per photo, shared by all tabs: the bar, the confirm and
    /// the delete count the same set, and a photo in two buckets carries one
    /// check. Switching tabs keeps every pick.
    func testBlurrySelectionIsPerPhotoAcrossTabs() {
        let viewModel = BlurryPhotosViewModel()

        viewModel.activeTab = .blurry
        viewModel.toggleSelection("both")
        viewModel.activeTab = .tooDark
        XCTAssertTrue(viewModel.selectedIds.contains("both"), "the same photo shows as selected on the other tab")
        XCTAssertEqual(viewModel.totalSelectedCount, 1)

        viewModel.activeTab = .overexposed
        viewModel.toggleSelection("overexposed-only")
        XCTAssertEqual(viewModel.totalSelectedCount, 2)

        // Deselecting on any tab deselects the photo everywhere.
        viewModel.activeTab = .blurry
        viewModel.toggleSelection("both")
        XCTAssertEqual(viewModel.totalSelectedCount, 1, "only the overexposed pick remains")
    }

    func testSmartCategoriesSelectionIsPerPhotoAcrossCategories() {
        let viewModel = SmartCategoriesViewModel()

        viewModel.activeCategory = .memes
        viewModel.toggleSelection("both")
        viewModel.activeCategory = .documents
        XCTAssertTrue(viewModel.selectedIds.contains("both"))
        XCTAssertEqual(viewModel.totalSelectedCount, 1)

        viewModel.activeCategory = .pets
        viewModel.toggleSelection("pets-only")
        XCTAssertEqual(viewModel.totalSelectedCount, 2)
    }

    // MARK: - Scan results are tied to a library generation (PR #2 finding)

    /// A scan that starts before a library change and finishes after it used to
    /// republish its pre-change count, so the home badge advertised results that
    /// no longer existed.
    func testScanResultRecordedBeforeALibraryChangeIsNotPublished() {
        let staleScan = ScanResults.captureStart(for: .blurry)
        // The library changed: cached counts expire and a new epoch starts.
        ScanResults.invalidate()
        XCTAssertNil(ScanResults.counts[.blurry], "invalidate must expire the cached count")

        // The pre-change scan finishes late: its count is dropped.
        ScanResults.record(count: 12, from: staleScan)
        XCTAssertNil(ScanResults.counts[.blurry], "a pre-change scan must not republish")

        // A scan that started after the change publishes normally.
        ScanResults.record(count: 7, from: ScanResults.captureStart(for: .blurry))
        XCTAssertEqual(ScanResults.counts[.blurry], 7)
    }

    /// A prune or delete re-derives its count from the CURRENT list, so it is
    /// accepted without an epoch — only a finished scan can be stale.
    func testDerivedRecordIsAcceptedAfterALibraryChange() {
        ScanResults.record(.screenshots, count: 3)
        ScanResults.invalidate()
        ScanResults.record(.screenshots, count: 2)
        XCTAssertEqual(ScanResults.counts[.screenshots], 2)
    }

    // MARK: - The change itself owns invalidation (PR #2 finding)

    /// The epoch advances from the library-change path, exactly once per
    /// generation. A screen can no longer clear counts on its first load — a
    /// recreated home view model used to wipe counts that were still valid.
    /// Finished scans expire on change; counts derived from the current list
    /// (a tool's own delete or prune) survive it.
    func testLibraryChangedAdvancesTheEpochOncePerGeneration() {
        ScanResults.record(count: 3, from: ScanResults.captureStart(for: .screenshots))

        let generation = 70_001
        ScanResults.libraryChanged(to: generation)
        XCTAssertNil(ScanResults.counts[.screenshots], "a finished scan expires on change")

        // Re-observing the same generation advances nothing: a scan published
        // now stays visible.
        ScanResults.record(count: 3, from: ScanResults.captureStart(for: .screenshots))
        ScanResults.libraryChanged(to: generation)
        XCTAssertEqual(ScanResults.counts[.screenshots], 3)

        // A genuinely new generation expires the scan again...
        ScanResults.libraryChanged(to: generation + 1)
        XCTAssertNil(ScanResults.counts[.screenshots])

        // ...while a count derived from the current list survives it.
        ScanResults.record(.screenshots, count: 2)
        ScanResults.libraryChanged(to: generation + 2)
        XCTAssertEqual(
            ScanResults.counts[.screenshots], 2,
            "a tool's own post-delete count survives the change its delete triggered"
        )
    }

    /// A scan that started before the change and finished after it is dropped,
    /// while a count derived from the current list — a tool's own delete or
    /// prune — survives it.
    func testCountDerivedAfterTheChangeSurvivesLibraryChanged() {
        let staleScan = ScanResults.captureStart(for: .blurry)
        ScanResults.libraryChanged(to: 70_002)
        ScanResults.record(count: 12, from: staleScan)
        XCTAssertNil(ScanResults.counts[.blurry], "a pre-change scan must not republish")

        ScanResults.record(.blurry, count: 7)
        XCTAssertEqual(ScanResults.counts[.blurry], 7)
    }

    private func makeAsset(id: String, isFavorite: Bool = false) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: .now,
            modificationDate: .now,
            pixelWidth: 4032,
            pixelHeight: 3024,
            duration: 0,
            fileSize: 8_000_000,
            filename: "\(id).jpg",
            isFavorite: isFavorite,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: true
        )
    }
}
