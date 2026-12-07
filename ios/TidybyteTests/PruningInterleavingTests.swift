import XCTest
@testable import Tidybyte

@MainActor
final class PruningInterleavingTests: XCTestCase {
    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(id: id, mediaType: .photo, creationDate: nil, modificationDate: nil,
                     pixelWidth: 10, pixelHeight: 10, duration: 0, fileSize: 100, filename: nil,
                     isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                     isScreenshot: true, isLocallyAvailable: true)
    }

    private func subsets(_ ids: [String]) -> [Set<String>] {
        (0..<(1 << ids.count)).map { mask in Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] }) }
    }

    func testScreenshotPrunePreservesRowsAndSelectionPublishedByRefresh() async {
        let ids = ["a", "b", "c"]
        let initial = ids.map(asset)
        let refreshed = [asset("new")] + initial
        for present in subsets(ids) {
            var loads = 0
            weak var owner: ScreenshotCleanerViewModel?
            let model = ScreenshotCleanerViewModel(loadScreenshots: {
                loads += 1
                return loads == 1 ? initial : refreshed
            }, existingAssetIDs: { snapshot in
                XCTAssertEqual(snapshot, ids)
                await owner?.refresh()
                owner?.selectedIds = ["new", "b"] // a selection changed while checking presence
                return present
            })
            owner = model
            await model.refresh()
            model.selectedIds = ["a"]
            await model.pruneDeleted()
            XCTAssertEqual(loads, 2)
            XCTAssertEqual(model.screenshots.map(\.id), ["new"] + ids.filter(present.contains))
            XCTAssertEqual(model.selectedIds, present.contains("b") ? ["new", "b"] : ["new"])
        }
    }

    func testScreenshotRefreshDrainsEveryChangeReceivedDuringPresenceChecks() async {
        let ids = ["a", "b", "c", "d", "e"]
        let photos = ids.map(asset)
        for changes in 1...4 {
            weak var owner: ScreenshotCleanerViewModel?
            var lookups = 0
            let model = ScreenshotCleanerViewModel(loadScreenshots: {
                // The runner owns the fetch already, so the change must wait for publication.
                await owner?.pruneDeleted()
                return photos
            }, existingAssetIDs: { snapshot in
                XCTAssertEqual(snapshot, Array(ids.dropFirst(lookups)))
                lookups += 1
                if lookups < changes { await owner?.pruneDeleted() }
                return Set(snapshot.dropFirst())
            })
            owner = model
            await model.refresh()
            XCTAssertEqual(lookups, changes)
            XCTAssertTrue(model.hasLoadedScreenshots)
            XCTAssertEqual(model.screenshots.map(\.id), Array(ids.dropFirst(changes)))
            XCTAssertEqual(model.totalSize, Int64(ids.count - changes) * 100)
        }
    }

    func testCancelledScreenshotDrainCannotChangeRestartedRefresh() async {
        let old = ["a", "b"].map(asset)
        for restart in [false, true] {
            for present in subsets(old.map(\.id)) {
                let replacement = ["b", "new"].map(asset)
                weak var owner: ScreenshotCleanerViewModel?
                var loads = 0
                let model = ScreenshotCleanerViewModel(loadScreenshots: {
                    loads += 1
                    if loads == 1 {
                        await owner?.pruneDeleted()
                        return old
                    }
                    return replacement
                }, existingAssetIDs: { snapshot in
                    XCTAssertEqual(snapshot, old.map(\.id))
                    guard let model = owner else { return [] }
                    model.cancelScan()
                    if restart { await Task { @MainActor in await model.refresh() }.value }
                    model.selectedIds = restart ? ["b", "new"] : ["b"]
                    return present
                })
                owner = model
                await model.refresh()
                XCTAssertEqual(loads, restart ? 2 : 1)
                XCTAssertEqual(model.hasLoadedScreenshots, restart)
                XCTAssertEqual(model.screenshots.map(\.id), (restart ? replacement : old).map(\.id))
                XCTAssertEqual(model.selectedIds, restart ? ["b", "new"] : ["b"])
            }
        }
    }

    func testBlurryPruneAppliesOnlyItsSnapshotWhileTheCallerStillOwnsTheWork() async {
        defer { ScanResults.resetForTesting() }
        let ids = ["a", "b", "c"]
        let initial = ids.map { AnalyzedPhoto(id: $0, asset: asset($0), blurScore: 1, luminance: 0.5, categories: [.blurry]) }
        let newer = AnalyzedPhoto(id: "new", asset: asset("new"), blurScore: 1, luminance: 0.5, categories: [.blurry])
        enum Change: CaseIterable { case completed, scanning, deleting, cancelled }
        for present in subsets(ids) {
            for change in Change.allCases {
                weak var owner: BlurryPhotosViewModel?
                var lookups = 0
                let model = BlurryPhotosViewModel(existingAssetIDs: { snapshot in
                    lookups += 1
                    XCTAssertEqual(snapshot, ids)
                    guard let model = owner else { return [] }
                    model.scanState = .scanning(0)
                    model.analyzedPhotos = [newer] + initial
                    model.selectedIds = ["new", "b"]
                    if change != .scanning { model.scanState = .completed }
                    if change == .deleting { model.isDeleting = true }
                    if change == .cancelled { withUnsafeCurrentTask { $0?.cancel() } }
                    return present
                })
                owner = model
                model.analyzedPhotos = initial
                model.scanState = .completed
                await Task { @MainActor in await model.pruneDeleted() }.value
                let kept = change == .completed ? present : Set(ids)
                XCTAssertEqual(lookups, 1)
                XCTAssertEqual(model.analyzedPhotos.map(\.id), ["new"] + ids.filter(kept.contains))
                XCTAssertEqual(model.selectedIds, kept.contains("b") ? ["new", "b"] : ["new"])
            }
        }
    }

    func testSmartCategoryPruneCannotApplyOldAnalysisToNewOrCancelledResults() async {
        defer { ScanResults.resetForTesting() }
        let ids = ["a", "b"]
        let initial = ids.map { CategorizedPhoto(id: $0, asset: asset($0), categories: [.documents]) }
        let fresh = CategorizedPhoto(id: "new", asset: asset("new"), categories: [.nature])
        enum Change: CaseIterable { case selection, replacement, libraryChange, deleting, cancelled }
        for unchanged in subsets(ids) {
            for change in Change.allCases {
                let model = SmartCategoriesViewModel()
                model.categorizedPhotos = initial
                model.scanState = .completed
                var lookups = 0
                await Task { @MainActor in
                    await model.pruneDeleted { snapshot in
                        lookups += 1
                        XCTAssertEqual(snapshot.map(\.id), ids)
                        model.selectedIds = ["b"]
                        switch change {
                        case .selection: break
                        case .replacement:
                            model.startScan()
                            model.scanState = .scanning(0)
                            model.cancelScan(persistCheckpoint: false)
                            XCTAssertEqual(model.scanState, .idle)
                            // Supply the replacement scan's overlapping publication.
                            model.scanState = .scanning(0)
                            model.categorizedPhotos = [fresh] + initial
                            model.selectedIds.insert(fresh.id)
                            model.scanState = .completed
                        case .libraryChange: ScanResults.invalidate()
                        case .deleting: model.isDeleting = true
                        case .cancelled: withUnsafeCurrentTask { $0?.cancel() }
                        }
                        return unchanged
                    }
                }.value
                let rows = change == .replacement ? ["new"] + ids :
                    change == .selection ? ids.filter(unchanged.contains) : ids
                XCTAssertEqual(lookups, 1)
                XCTAssertEqual(model.categorizedPhotos.map(\.id), rows)
                XCTAssertEqual(model.selectedIds, Set(rows).intersection(["new", "b"]))
            }
        }
    }
}
