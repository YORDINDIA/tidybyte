import XCTest
@testable import Tidybyte

/// Start Over on the Cleanup home for a windowed tool's scan that is still in
/// flight, and the rule for when the Scan More footer may start a scan by itself.
///
/// The footer's own `onAppear` needs a screen, so what is tested here is what it
/// is driven by: `allowsAutomaticScanMore` on the three view models. A run's
/// `scan(token:)` needs the photo library and is the one that registers the
/// handlers, so the tests register them the way it does.
@MainActor
final class ScanLeftoversTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!
    private var originalBlurSensitivity: Any?

    private static let interruptionKeys = [
        "scanInterruptions.blurry", "scanInterruptions.textPhotos", "scanInterruptions.smartCategories"
    ]

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        originalBlurSensitivity = UserDefaults.standard.object(forKey: AppPreferences.Key.blurSensitivity)
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "ScanLeftoversTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
        AppPreferences.saveBlurSensitivity(.medium)
        for key in Self.interruptionKeys { UserDefaults.standard.removeObject(forKey: key) }
        PartialScanDiscard.resetForTesting()
        ScanResults.resetForTesting()
    }

    override func tearDown() async throws {
        PartialScanDiscard.resetForTesting()
        for key in Self.interruptionKeys { UserDefaults.standard.removeObject(forKey: key) }
        SavedScanStore.removeAll()
        SavedScanStore.directory = originalDirectory
        SavedScanStore.isEnabled = originalEnabled
        SavedScanStore.canTrustLibrary = originalTrust
        SavedScanStore.canPersistScan = originalCanPersist
        UserDefaults.standard.set(originalBlurSensitivity, forKey: AppPreferences.Key.blurSensitivity)
        ScanResults.resetForTesting()
        try await super.tearDown()
    }

    // MARK: - Helpers

    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo,
            creationDate: Date.now.addingTimeInterval(-100 * 86_400),
            modificationDate: nil, pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
    }

    private final class Counter {
        var value = 0
    }

    // MARK: - The registry

    func testAHandlerRunsOnlyForItsToolAndIsForgottenOnReset() {
        let blurry = Counter()
        let others = Counter()
        PartialScanDiscard.register(.blurry) { blurry.value += 1 }
        PartialScanDiscard.register(.textPhotos) { others.value += 1 }
        XCTAssertTrue(PartialScanDiscard.hasHandler(for: .blurry))
        XCTAssertFalse(PartialScanDiscard.hasHandler(for: .smartCategories))

        PartialScanDiscard.discard(.blurry)
        PartialScanDiscard.discard(.smartCategories)
        XCTAssertEqual(blurry.value, 1)
        XCTAssertEqual(others.value, 0)

        PartialScanDiscard.resetForTesting()
        PartialScanDiscard.discard(.blurry)
        XCTAssertEqual(blurry.value, 1)
        XCTAssertFalse(PartialScanDiscard.hasHandler(for: .blurry))
    }

    func testANewRunReplacesTheHandlerOfTheOneBefore() {
        let first = Counter()
        let second = Counter()
        PartialScanDiscard.register(.smartCategories) { first.value += 1 }
        PartialScanDiscard.register(.smartCategories) { second.value += 1 }
        PartialScanDiscard.discard(.smartCategories)
        XCTAssertEqual(first.value, 0)
        XCTAssertEqual(second.value, 1)
    }

    func testStartOverWithNoHandlerStillStartsOver() {
        // A tool that never registered (Duplicates, say) only loses its checkpoint.
        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.duplicates)
        XCTAssertFalse(ScanSessionCoordinator.shared.isRunning(.duplicates))
    }

    // MARK: - Text Photos

    private func restoredTextPhotos(window: (cursor: Int, listCount: Int)?) async -> TextPhotosViewModel {
        SavedScanStore.save(
            TextPhotosViewModel.SavedScan(
                scannedAt: Date(timeIntervalSince1970: 100), age: .oneMonth,
                photos: ["a": TextPhotosViewModel.SavedPhoto(characterCount: 120, modified: nil)]
            ),
            name: TextPhotosViewModel.savedName
        )
        if let window {
            let payload = TextPhotosViewModel.CheckpointPayload(
                candidateIds: (0..<window.listCount).map { String(format: "p%05d", $0) },
                cursor: window.cursor, scanDate: .now, photos: [:],
                skippedAnalysisCount: 0, failedAnalysisCount: 0, selectedIds: []
            )
            SavedScanStore.saveCheckpoint(
                payload, name: TextPhotosViewModel.savedName, stamp: TextPhotoScan.checkpointStamp,
                phase: TextPhotoScan.partialPhase, cursor: window.cursor, processedCount: window.cursor,
                totalCount: window.listCount, progress: Float(window.cursor) / Float(window.listCount),
                libraryEpoch: 0, scope: .full, runID: UUID(), startedAt: .now
            )
        }
        let model = TextPhotosViewModel()
        await model.restoreSavedScan { _ in ["a": self.asset("a")] }
        return model
    }

    func testStartOverOnTheHomeEmptiesAPartialTextPhotosScan() async {
        let model = await restoredTextPhotos(window: (10, 40))
        XCTAssertTrue(model.hasMore)
        XCTAssertEqual(model.photos.map(\.id), ["a"])
        PartialScanDiscard.register(.textPhotos) { [weak model] in model?.discardSavedPartialScan() }

        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.textPhotos)

        let next = TextPhotosViewModel()
        await next.restoreSavedScan { _ in ["a": self.asset("a")] }
        XCTAssertEqual(next.scanState, .idle, "the partial scan is not shown as the whole library")
        XCTAssertTrue(next.photos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    func testStartOverOnTheHomeKeepsAFinishedTextPhotosScan() async {
        let model = await restoredTextPhotos(window: nil)
        XCTAssertFalse(model.hasMore)
        PartialScanDiscard.register(.textPhotos) { [weak model] in model?.discardSavedPartialScan() }

        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.textPhotos)

        let next = TextPhotosViewModel()
        await next.restoreSavedScan { _ in ["a": self.asset("a")] }
        XCTAssertEqual(next.photos.map(\.id), ["a"], "the last finished scan is still the one to show")
    }

    // MARK: - Blurry Photos

    private func restoredBlurry(window: BlurryPhotosViewModel.SavedScan.Window?) async -> BlurryPhotosViewModel {
        let scan = BlurryPhotosViewModel.SavedScan(
            scannedAt: Date(timeIntervalSince1970: 100),
            photos: [BlurryPhotosViewModel.SavedPhoto(
                id: "a", blurScore: 0.8, luminance: 0.4, categories: [.blurry], smudgeConfidence: nil, modified: nil
            )],
            supportsLensSmudge: false, skippedScreenshotCount: 0, skippedAnalysisCount: 0, skippedSmudgeCount: 0,
            window: window
        )
        SavedScanStore.save(scan, name: BlurryPhotosViewModel.savedName, stamp: BlurSensitivity.medium.rawValue)
        let byID = ["a": asset("a")]
        let model = BlurryPhotosViewModel(loadSavedAssets: { _ in byID }, existingAssetIDs: { Set($0) })
        await model.restoreSavedScan()
        return model
    }

    private func freshBlurry() -> BlurryPhotosViewModel {
        let byID = ["a": asset("a")]
        return BlurryPhotosViewModel(loadSavedAssets: { _ in byID }, existingAssetIDs: { Set($0) })
    }

    func testStartOverOnTheHomeEmptiesAPartialBlurryScan() async {
        let model = await restoredBlurry(window: .init(scanned: 1_000, total: 24_000))
        XCTAssertTrue(model.hasMore)
        XCTAssertEqual(model.analyzedPhotos.map(\.id), ["a"])
        PartialScanDiscard.register(.blurry) { [weak model] in model?.discardSavedPartialScan() }

        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.blurry)

        let next = freshBlurry()
        await next.restoreSavedScan()
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.analyzedPhotos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    func testStartOverOnTheHomeKeepsAFinishedBlurryScan() async {
        let model = await restoredBlurry(window: nil)
        XCTAssertFalse(model.hasMore)
        PartialScanDiscard.register(.blurry) { [weak model] in model?.discardSavedPartialScan() }

        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.blurry)

        let next = freshBlurry()
        await next.restoreSavedScan()
        XCTAssertEqual(next.analyzedPhotos.map(\.id), ["a"])
    }

    // MARK: - Smart Categories

    private var smartStamp: String { AppPreferences.smartCategorySensitivity().rawValue }

    private func restoredSmartCategories(scanned: Int?, total: Int?) async -> SmartCategoriesViewModel {
        let scan = SmartCategoriesViewModel.SavedScan(
            scannedAt: Date(timeIntervalSince1970: 100),
            photos: [SmartCategoriesViewModel.SavedPhoto(
                id: "a", categories: [.memes], contentLabels: [:], wasAnalyzed: true, modified: nil
            )],
            skippedAnalysisCount: 0, analyzedPhotoCount: scanned ?? 1,
            scannedCount: scanned, libraryTotal: total
        )
        SavedScanStore.save(scan, name: SmartCategoriesViewModel.savedName, stamp: smartStamp)
        let model = SmartCategoriesViewModel()
        await model.restoreSavedScan { _ in ["a": self.asset("a")] }
        return model
    }

    func testStartOverOnTheHomeEmptiesAPartialSmartCategoriesScan() async {
        let model = await restoredSmartCategories(scanned: 1_000, total: 4_000)
        XCTAssertTrue(model.hasMore)
        XCTAssertEqual(model.categorizedPhotos.map(\.id), ["a"])
        PartialScanDiscard.register(.smartCategories) { [weak model] in model?.discardSavedPartialScan() }

        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.smartCategories)

        let next = SmartCategoriesViewModel()
        await next.restoreSavedScan { _ in ["a": self.asset("a")] }
        XCTAssertEqual(next.scanState, .idle)
        XCTAssertTrue(next.categorizedPhotos.isEmpty)
        XCTAssertFalse(next.hasMore)
    }

    func testStartOverOnTheHomeKeepsAFinishedSmartCategoriesScan() async {
        let model = await restoredSmartCategories(scanned: nil, total: nil)
        XCTAssertFalse(model.hasMore)
        PartialScanDiscard.register(.smartCategories) { [weak model] in model?.discardSavedPartialScan() }

        ScanSessionCoordinator.shared.startOverDiscardingPartialScan(.smartCategories)

        let next = SmartCategoriesViewModel()
        await next.restoreSavedScan { _ in ["a": self.asset("a")] }
        XCTAssertEqual(next.categorizedPhotos.map(\.id), ["a"])
    }

    // MARK: - The footer's automatic scan

    func testTheFooterScansByItselfUntilTheSystemKeepsEndingRuns() {
        let textPhotos = TextPhotosViewModel()
        let blurry = freshBlurry()
        let smart = SmartCategoriesViewModel()
        XCTAssertTrue(textPhotos.allowsAutomaticScanMore)
        XCTAssertTrue(blurry.allowsAutomaticScanMore)
        XCTAssertTrue(smart.allowsAutomaticScanMore)

        for key in Self.interruptionKeys {
            UserDefaults.standard.set(ScanInterruptionGuard.maxAutoResumes, forKey: key)
        }
        XCTAssertFalse(textPhotos.allowsAutomaticScanMore, "only the button starts a run now")
        XCTAssertFalse(blurry.allowsAutomaticScanMore)
        XCTAssertFalse(smart.allowsAutomaticScanMore)

        for key in Self.interruptionKeys { UserDefaults.standard.removeObject(forKey: key) }
        XCTAssertTrue(textPhotos.allowsAutomaticScanMore, "a run that ends normally resets the count")
        XCTAssertTrue(blurry.allowsAutomaticScanMore)
        XCTAssertTrue(smart.allowsAutomaticScanMore)
    }
}
