import XCTest
@testable import Tidybyte

/// Saved scans and checked items: they round-trip, a scan made with other
/// settings or an older file format does not load, limited access saves and
/// restores no picks, and Clear removes all.
@MainActor
final class SavedScanStoreTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "SavedScansTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
    }

    override func tearDown() async throws {
        SavedScanStore.removeAll()
        SavedScanStore.directory = originalDirectory
        SavedScanStore.isEnabled = originalEnabled
        SavedScanStore.canTrustLibrary = originalTrust
        SavedScanStore.canPersistScan = originalCanPersist
        try await super.tearDown()
    }

    private struct Payload: Codable, Equatable, Sendable {
        let ids: [String]
    }

    private struct ProgressPayload: Codable, Equatable, Sendable {
        let ids: [String]
    }

    func testRoundTrip() async {
        SavedScanStore.save(Payload(ids: ["a", "b"]), name: "tool", stamp: "medium")
        let loaded = await SavedScanStore.load(Payload.self, name: "tool", stamp: "medium")
        XCTAssertEqual(loaded?.payload, Payload(ids: ["a", "b"]))
    }

    /// Results made with another sensitivity must not show as current.
    func testAnotherStampDoesNotLoad() async {
        SavedScanStore.save(Payload(ids: ["a"]), name: "tool", stamp: "medium")
        let loaded = await SavedScanStore.load(Payload.self, name: "tool", stamp: "high")
        XCTAssertNil(loaded)
    }

    func testAFileOfAnotherShapeDoesNotLoad() async {
        SavedScanStore.save(["not", "a", "payload"], name: "tool")
        let loaded = await SavedScanStore.load(Payload.self, name: "tool")
        XCTAssertNil(loaded)
    }

    /// A file from an older format version does not load, even when its payload
    /// would still decode.
    func testAnOlderFormatVersionDoesNotLoad() async throws {
        let old = #"{"version":0,"savedAt":0,"stamp":"","payload":{"ids":["a"]}}"#
        try FileManager.default.createDirectory(at: SavedScanStore.directory, withIntermediateDirectories: true)
        try Data(old.utf8).write(to: SavedScanStore.directory.appending(path: "tool.json"))
        let loaded = await SavedScanStore.load(Payload.self, name: "tool")
        XCTAssertNil(loaded)
    }

    func testSelectionRoundTripAndClear() async {
        SavedScanStore.saveSelection(["b", "a"], name: "tool")
        let saved = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(saved, ["a", "b"])
        SavedScanStore.removeAll()
        let cleared = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(cleared, [])
    }

    func testCheckpointRoundTripStoresProgressMetadataAndLimitedScope() async {
        let started = Date(timeIntervalSince1970: 100)
        let runID = UUID()
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["a"]),
            name: "progress",
            stamp: "medium",
            phase: "analyze",
            cursor: 3,
            processedCount: 3,
            totalCount: 10,
            progress: 0.3,
            libraryEpoch: 7,
            scope: .limited,
            runID: runID,
            startedAt: started
        )
        await SavedScanStore.flush()

        let loaded = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress", stamp: "medium")
        XCTAssertEqual(loaded?.runID, runID)
        XCTAssertEqual(loaded?.startedAt, started)
        XCTAssertEqual(loaded?.phase, "analyze")
        XCTAssertEqual(loaded?.cursor, 3)
        XCTAssertEqual(loaded?.processedCount, 3)
        XCTAssertEqual(loaded?.totalCount, 10)
        XCTAssertEqual(loaded?.progress, 0.3)
        XCTAssertEqual(loaded?.libraryEpoch, 7)
        XCTAssertEqual(loaded?.scope, .limited)
        XCTAssertEqual(loaded?.payload, ProgressPayload(ids: ["a"]))
    }

    func testOlderRunCannotOverwriteNewerCheckpoint() async {
        let older = Date(timeIntervalSince1970: 100)
        let newer = Date(timeIntervalSince1970: 200)
        let oldRun = UUID()
        let newRun = UUID()
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["old"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: oldRun, startedAt: older
        )
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["new"]), name: "progress", phase: "scan", cursor: 2,
            processedCount: 2, totalCount: 2, progress: 1, libraryEpoch: 1,
            scope: .full, runID: newRun, startedAt: newer
        )
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["late-old"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: oldRun, startedAt: older
        )
        await SavedScanStore.flush()

        let loaded = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress")
        XCTAssertEqual(loaded?.runID, newRun)
        XCTAssertEqual(loaded?.payload, ProgressPayload(ids: ["new"]))
    }

    func testCheckpointStampAndClear() async {
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["a"]), name: "progress", stamp: "medium", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 1, progress: 1, libraryEpoch: 1,
            scope: .full, runID: UUID(), startedAt: .now
        )
        await SavedScanStore.flush()
        let wrongStamp = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress", stamp: "high")
        XCTAssertNil(wrongStamp)

        SavedScanStore.removeCheckpoint(name: "progress")
        await SavedScanStore.flush()
        let cleared = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress", stamp: "medium")
        XCTAssertNil(cleared)
    }

    func testClearBlocksLateOlderRunButAllowsNewRun() async {
        let oldRun = UUID()
        let oldStart = Date(timeIntervalSince1970: 100)
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["old"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: oldRun, startedAt: oldStart
        )
        await SavedScanStore.flush()
        SavedScanStore.removeCheckpoint(name: "progress")
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["late-old"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: oldRun, startedAt: oldStart
        )
        let newStart = Date(timeIntervalSinceNow: 1)
        let newRun = UUID()
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["new"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: newRun, startedAt: newStart
        )
        await SavedScanStore.flush()

        let loaded = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress")
        XCTAssertEqual(loaded?.runID, newRun)
        XCTAssertEqual(loaded?.payload, ProgressPayload(ids: ["new"]))
    }

    func testRemovedCheckpointRejectsLateSaveWhenNoNewRunStarts() async {
        let runID = UUID()
        let startedAt = Date(timeIntervalSinceNow: -1)
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["before-clear"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: runID, startedAt: startedAt
        )
        await SavedScanStore.flush()

        SavedScanStore.removeCheckpoint(name: "progress")
        // This models a callback already in flight when Start Over clears the
        // scan. It must not recreate the removed checkpoint.
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["late-callback"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: runID, startedAt: startedAt
        )
        await SavedScanStore.flush()

        let loaded = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress")
        XCTAssertNil(loaded)
    }

    func testRemoveAllRejectsLateSaveAndAllowsNewRun() async {
        let oldRun = UUID()
        let oldStart = Date(timeIntervalSinceNow: -1)
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["before-clear"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: oldRun, startedAt: oldStart
        )
        await SavedScanStore.flush()

        SavedScanStore.removeAll()
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["late-old"]), name: "progress", phase: "scan", cursor: 1,
            processedCount: 1, totalCount: 2, progress: 0.5, libraryEpoch: 1,
            scope: .full, runID: oldRun, startedAt: oldStart
        )

        let newRun = UUID()
        let newStart = Date(timeIntervalSinceNow: 1)
        SavedScanStore.saveCheckpoint(
            ProgressPayload(ids: ["new"]), name: "progress", phase: "scan", cursor: 2,
            processedCount: 2, totalCount: 2, progress: 1, libraryEpoch: 1,
            scope: .full, runID: newRun, startedAt: newStart
        )
        await SavedScanStore.flush()

        let loaded = await SavedScanStore.loadCheckpoint(ProgressPayload.self, name: "progress")
        XCTAssertEqual(loaded?.runID, newRun)
        XCTAssertEqual(loaded?.payload, ProgressPayload(ids: ["new"]))
    }

    func testScanScopeMapsAuthorizationStatuses() {
        XCTAssertEqual(SavedScanStore.scanScope(for: .authorized), .full)
        XCTAssertEqual(SavedScanStore.scanScope(for: .limited), .limited)
        XCTAssertNil(SavedScanStore.scanScope(for: .denied))
        XCTAssertNil(SavedScanStore.scanScope(for: .restricted))
        XCTAssertNil(SavedScanStore.scanScope(for: .notDetermined))
    }

    /// With limited access the visible picks must not replace the saved set,
    /// and nothing is restored.
    func testLimitedAccessNeitherSavesNorRestoresPicks() async {
        SavedScanStore.saveSelection(["a", "b"], name: "tool")
        SavedScanStore.canTrustLibrary = { false }
        SavedScanStore.saveSelection(["a"], name: "tool")
        let whileLimited = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(whileLimited, [])
        SavedScanStore.canTrustLibrary = { true }
        let afterwards = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(afterwards, ["a", "b"])
    }

    /// Unit tests run inside the app; with the store off nothing is written.
    func testOffWritesAndReadsNothing() async {
        SavedScanStore.isEnabled = false
        SavedScanStore.save(Payload(ids: ["a"]), name: "tool")
        SavedScanStore.isEnabled = true
        let loaded = await SavedScanStore.load(Payload.self, name: "tool")
        XCTAssertNil(loaded)
    }

    /// PhotoKit dates carry fractions of a second. A restore compares them, so
    /// one that survives the JSON round trip must still match.
    func testFractionalModificationDatesStillMatchAfterARoundTrip() async throws {
        let modified = Date(timeIntervalSinceReferenceDate: 754_123_456.789_123_4)
        let text = TextPhotosViewModel.SavedScan(scannedAt: .now, age: .oneMonth, photos: ["a": .init(characterCount: 99, modified: modified)])
        SavedScanStore.save(text, name: "dates")
        let loaded = await SavedScanStore.load(TextPhotosViewModel.SavedScan.self, name: "dates")
        let restored = try XCTUnwrap(loaded?.payload.photos["a"]?.modified)
        XCTAssertTrue(SavedScanStore.sameModification(restored, modified))
        XCTAssertFalse(SavedScanStore.sameModification(restored, modified.addingTimeInterval(1)), "an edit changes it")
        // The tolerance itself: under a millisecond matches, over it does not.
        XCTAssertTrue(SavedScanStore.sameModification(modified, modified.addingTimeInterval(0.000_5)))
        XCTAssertFalse(SavedScanStore.sameModification(modified, modified.addingTimeInterval(0.002)))
        XCTAssertTrue(SavedScanStore.sameModification(nil, nil))
        XCTAssertFalse(SavedScanStore.sameModification(nil, modified))
    }

    func testBlurryRestorePrunesChangesDuringTheReadAndKeepsItsScanSensitivity() async {
        let key = AppPreferences.Key.blurSensitivity
        let oldPreference = UserDefaults.standard.object(forKey: key)
        defer {
            UserDefaults.standard.set(oldPreference, forKey: key)
            ScanResults.resetForTesting()
        }
        let ids = ["left", "right"]
        let photos = ids.map { id in
            AssetSummary(id: id, mediaType: .photo, creationDate: nil, modificationDate: nil,
                         pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
                         isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                         isScreenshot: false, isLocallyAvailable: true)
        }
        let byID = Dictionary(uniqueKeysWithValues: photos.map { ($0.id, $0) })
        let name = BlurryPhotosViewModel.savedName
        let scan = BlurryPhotosViewModel.SavedScan(
            scannedAt: Date(timeIntervalSince1970: 100),
            photos: ids.map { .init(id: $0, blurScore: 0.8, luminance: 0.4, categories: [.blurry],
                                    smudgeConfidence: nil, modified: nil) },
            supportsLensSmudge: false, skippedScreenshotCount: 0, skippedAnalysisCount: 0, skippedSmudgeCount: 0
        )
        for changed in [false, true] {
            for remaining in 0..<4 {
                let present = Set(ids.indices.filter { remaining & (1 << $0) != 0 }.map { ids[$0] })
                for selection in 0..<4 {
                    let picks = Set(ids.indices.filter { selection & (1 << $0) != 0 }.map { ids[$0] })
                    AppPreferences.saveBlurSensitivity(.medium)
                    SavedScanStore.save(scan, name: name, stamp: BlurSensitivity.medium.rawValue)
                    SavedScanStore.saveSelection(picks, name: name)
                    var checks = 0
                    let model = BlurryPhotosViewModel(loadSavedAssets: { request in
                        XCTAssertEqual(request, ids)
                        AppPreferences.saveBlurSensitivity(.high)
                        if changed { ScanResults.invalidate() }
                        return byID
                    }, existingAssetIDs: { request in
                        checks += 1
                        XCTAssertEqual(request, ids)
                        return present
                    })
                    await model.restoreSavedScan()
                    let expected = changed ? ids.filter(present.contains) : ids
                    XCTAssertEqual(checks, changed ? 1 : 0)
                    XCTAssertEqual(model.analyzedPhotos.map(\.id), expected)
                    XCTAssertEqual(model.selectedIds, picks.intersection(expected))
                    let saved = await SavedScanStore.load(BlurryPhotosViewModel.SavedScan.self, name: name,
                                                          stamp: BlurSensitivity.medium.rawValue)
                    XCTAssertEqual(saved?.payload.photos.map(\.id), expected)
                    let wrongStamp = await SavedScanStore.load(BlurryPhotosViewModel.SavedScan.self, name: name,
                                                               stamp: BlurSensitivity.high.rawValue)
                    XCTAssertNil(wrongStamp)
                }
            }
        }
    }

    private let frameIDs = ["c", "b", "a"]

    private func subsets(of ids: [String]) -> [[String]] {
        (0..<(1 << ids.count)).map { mask in
            ids.enumerated().compactMap { index, id in mask & (1 << index) == 0 ? nil : id }
        }
    }

    private func frame(_ id: String) -> AssetSummary {
        AssetSummary(id: id, mediaType: .photo, creationDate: nil, modificationDate: nil,
                     pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
                     isFavorite: false, isBurst: true, burstIdentifier: nil, isLivePhoto: false,
                     isScreenshot: false, isLocallyAvailable: true)
    }

    func testRestoredDuplicateAndSimilarGroupsProtectEveryCurrentKeeper() async {
        defer { ScanResults.resetForTesting() }
        SavedScanStore.canPersistScan = { false } // Exercise the completed-scan restore, with no resumable scan.
        let reasons: [BestReason] = [.favorite, .highestRes, .userChosen]
        let secondary = ["x", "y"]
        let window = 60.0
        for (index, savedKeeper) in frameIDs.enumerated() {
            let similarScan = SimilarPhotosViewModel.SavedScan(scannedAt: .now, groups: [
                .init(id: "primary", assetIds: frameIDs, bestAssetId: savedKeeper, qualityScores: [:], bestReason: reasons[index]),
                .init(id: "secondary", assetIds: secondary, bestAssetId: "x", qualityScores: [:], bestReason: .sharpest)
            ])
            let duplicateScan = DuplicateFinderViewModel.SavedScan(scannedAt: .now, scanType: .all,
                exactGroups: [.init(id: "primary", assetIds: frameIDs, bestAssetId: savedKeeper)],
                visualGroups: [.init(id: "secondary", assetIds: secondary, bestAssetId: "x")], skippedICloudCount: 0)
            for visible in subsets(of: frameIDs) {
                let secondarySurvives = visible.contains("c")
                let live = visible + (secondarySurvives ? secondary : ["y"])
                let photos = Dictionary(uniqueKeysWithValues: live.map { ($0, frame($0)) })
                let loadSummaries: @MainActor ([String]) async -> [String: AssetSummary] = { requested in
                    let ids = Set(requested)
                    return photos.filter { ids.contains($0.key) }
                }
                var groups: [String] = []
                var keepers: [String] = []
                var explanations: [BestReason] = []
                if visible.count >= 2 {
                    groups.append("primary")
                    keepers.append(visible.contains(savedKeeper) ? savedKeeper : visible[0])
                    explanations.append(visible.contains(savedKeeper) ? reasons[index] : .bestOverall)
                }
                if secondarySurvives {
                    groups.append("secondary")
                    keepers.append("x")
                    explanations.append(.sharpest)
                }
                let groupedIDs = (visible.count >= 2 ? visible : []) + (secondarySurvives ? secondary : [])
                for marked in subsets(of: frameIDs) {
                    let picks = Set(marked + ["y", "unknown"])
                    let expected = picks.intersection(groupedIDs).subtracting(keepers)
                    SavedScanStore.save(similarScan, name: SimilarPhotosViewModel.savedName, stamp: String(window))
                    SavedScanStore.saveSelection(picks, name: SimilarPhotosViewModel.savedName)
                    let similar = SimilarPhotosViewModel()
                    await similar.restoreSavedScan(timeWindow: window, loadSummaries: loadSummaries)
                    XCTAssertEqual(similar.groups.map(\.id), groups)
                    XCTAssertEqual(similar.groups.map(\.bestAssetId), keepers)
                    XCTAssertEqual(similar.groups.map(\.bestReason), explanations)
                    XCTAssertEqual(similar.selectedForDeletion, expected)

                    SavedScanStore.save(duplicateScan, name: DuplicateFinderViewModel.savedName)
                    SavedScanStore.saveSelection(picks, name: DuplicateFinderViewModel.savedName)
                    let duplicates = DuplicateFinderViewModel()
                    await duplicates.restoreSavedScan(loadSummaries: loadSummaries)
                    XCTAssertEqual(duplicates.allGroups.map(\.id), groups)
                    XCTAssertEqual(duplicates.allGroups.map(\.bestAssetId), keepers)
                    XCTAssertEqual(duplicates.selectedForDeletion, expected)

                    if visible.count == frameIDs.count {
                        duplicates.pruneGone([savedKeeper])
                        let survivors = visible.filter { $0 != savedKeeper }
                        // Metadata ties go to the smallest ID after a live removal.
                        let promoted = survivors.min()!
                        XCTAssertEqual(duplicates.exactGroups.first?.bestAssetId, promoted)
                        XCTAssertEqual(duplicates.selectedForDeletion, expected.subtracting([savedKeeper, promoted]))
                    }
                }
            }
        }
    }

    func testRestoredManualBurstBestRequiresTheChosenFrameInItsOriginalGroup() async {
        for savedKeeper in frameIDs {
            for primary in subsets(of: frameIDs) {
                // Removed primary frames still exist, but in a different burst.
                let other = ["x", "y"] + frameIDs.filter { !primary.contains($0) }
                let live = ["primary": primary.map(frame), "other": other.map(frame)]
                let keepsManual = primary.contains(savedKeeper)
                let primaryKeeper = keepsManual ? savedKeeper : primary.min()
                let otherKeeper = other.min()!
                for marked in subsets(of: frameIDs) {
                    let choices = BurstCleanerViewModel.SavedChoices(
                        selected: Set(marked + ["absent"]), touchedGroups: ["primary", "absent"],
                        manualBests: ["primary": savedKeeper, "absent": "absent"])
                    SavedScanStore.save(choices, name: BurstCleanerViewModel.savedName)
                    let model = BurstCleanerViewModel(fetchBursts: { live })
                    await model.load()
                    XCTAssertEqual(model.manuallySetBest, keepsManual ? ["primary"] : [])
                    XCTAssertEqual(model.touchedGroups, primary.isEmpty ? [] : ["primary"])
                    XCTAssertEqual(model.groups.first { $0.id == "primary" }?.bestAssetId, primaryKeeper)
                    XCTAssertEqual(model.groups.first { $0.id == "other" }?.bestAssetId, otherKeeper)
                    let explicitPicks = primary.filter { marked.contains($0) && $0 != primaryKeeper }
                    let automaticPicks = other.filter { $0 != otherKeeper }
                    XCTAssertEqual(model.selectedForDeletion, Set(explicitPicks + automaticPicks))
                }
            }
        }
    }

    /// The tools' payloads encode and decode as saved, including the enum sets.
    func testToolPayloadsRoundTrip() async throws {
        let blurry = BlurryPhotosViewModel.SavedScan(
            scannedAt: Date(timeIntervalSince1970: 1_000),
            photos: [.init(id: "a", blurScore: 0.8, luminance: 0.4, categories: [.blurry, .tooDark],
                           smudgeConfidence: nil, modified: Date(timeIntervalSince1970: 500))],
            supportsLensSmudge: true,
            skippedScreenshotCount: 2,
            skippedAnalysisCount: 1,
            skippedSmudgeCount: 3
        )
        SavedScanStore.save(blurry, name: "blurry", stamp: "medium")
        let loadedBlurry = await SavedScanStore.load(BlurryPhotosViewModel.SavedScan.self, name: "blurry", stamp: "medium")
        let restored = try XCTUnwrap(loadedBlurry?.payload)
        XCTAssertEqual(restored.photos.first?.categories, [.blurry, .tooDark])
        XCTAssertEqual(restored.photos.first?.modified, Date(timeIntervalSince1970: 500))
        XCTAssertEqual(restored.skippedScreenshotCount, 2)
        XCTAssertEqual(restored.skippedAnalysisCount, 1)
        XCTAssertEqual(restored.skippedSmudgeCount, 3)

        let text = TextPhotosViewModel.SavedScan(scannedAt: .now, age: .threeMonths, photos: ["a": .init(characterCount: 120, modified: nil)])
        SavedScanStore.save(text, name: "text")
        let loadedText = await SavedScanStore.load(TextPhotosViewModel.SavedScan.self, name: "text")
        XCTAssertEqual(loadedText?.payload.age, .threeMonths)
    }
}
