import XCTest
@testable import Tidybyte

extension SavedScanStoreTests {
    private func savedAsset(_ id: String, modified: Date? = nil) -> AssetSummary {
        AssetSummary(id: id, mediaType: .photo, creationDate: nil, modificationDate: modified,
                     pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 2_000_000_000, filename: nil,
                     isFavorite: false, isBurst: false, burstIdentifier: nil,
                     isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true)
    }

    /// These flags are measured inside the production store's codec callbacks.
    private struct WorkerPayload: Codable, Sendable {
        let ids: [Int]
        let encodedOnMain: Bool
        let decodedOnMain: Bool

        init(_ ids: [Int]) {
            self.ids = ids
            encodedOnMain = false
            decodedOnMain = false
        }

        init(from decoder: Decoder) throws {
            var values = try decoder.unkeyedContainer()
            ids = try values.decode([Int].self)
            encodedOnMain = try values.decode(Bool.self)
            decodedOnMain = Thread.isMainThread
        }

        func encode(to encoder: Encoder) throws {
            var values = encoder.unkeyedContainer()
            try values.encode(ids)
            try values.encode(Thread.isMainThread)
        }
    }

    func testCompletedScanFilesAreEncodedAndDecodedOffMainInSubmissionOrder() async throws {
        for count in [0, 1, 31, 25_000] {
            let ids = Array(0..<count)
            for newest in [ids, Array(ids.reversed())] {
                SavedScanStore.save(WorkerPayload([-1]), name: "worker")
                SavedScanStore.save(WorkerPayload(newest), name: "worker")
                let result = await SavedScanStore.load(WorkerPayload.self, name: "worker")
                let loaded = try XCTUnwrap(result?.payload)
                XCTAssertEqual(loaded.ids, newest)
                XCTAssertFalse(loaded.encodedOnMain)
                XCTAssertFalse(loaded.decodedOnMain)
            }
        }
    }

    func testOnlyMatchingVersionsAndSettingsCanRestoreADecodableScan() async throws {
        let stamps = ["", "normal", "strict"]
        let current = SavedScanStore.formatVersion
        let file = SavedScanStore.directory.appending(path: "versioned.json")
        for writtenStamp in stamps {
            SavedScanStore.save(["two", "one"], name: "versioned", stamp: writtenStamp)
            await SavedScanStore.flush()
            var envelope = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
            for delta in [-2, -1, 0, 1, 2] {
                envelope["version"] = current + delta
                try JSONSerialization.data(withJSONObject: envelope).write(to: file, options: .atomic)
                for readStamp in stamps {
                    let restored = await SavedScanStore.load([String].self, name: "versioned", stamp: readStamp)
                    XCTAssertEqual(restored?.payload, delta == 0 && readStamp == writtenStamp ? ["two", "one"] : nil)
                }
            }
        }
    }

    func testLimitedLargeFileLoadsPreserveAllPreviouslySavedFullAccessPicks() async {
        let ids = ["left", "middle", "right"]
        let assets = ids.map { savedAsset($0) }
        let name = LargeFilesViewModel.savedName
        for pickedMask in 0..<8 {
            let saved = Set(ids.indices.filter { pickedMask & (1 << $0) != 0 }.map { ids[$0] })
            for visibleMask in 0..<8 {
                SavedScanStore.canTrustLibrary = { CompressionJournal.canReadLibrary(.authorized) }
                SavedScanStore.saveSelection(saved, name: name)
                SavedScanStore.canTrustLibrary = { CompressionJournal.canReadLibrary(.limited) }
                let visible = assets.indices.filter { visibleMask & (1 << $0) != 0 }.map { assets[$0] }
                let limited = LargeFilesViewModel()
                await limited.load(fetchAssets: { visible })
                XCTAssertTrue(limited.selectedIds.isEmpty)
                limited.selectedIds = Set(visible.map(\.id))
                let hidden = await SavedScanStore.selection(name: name)
                XCTAssertTrue(hidden.isEmpty)
                SavedScanStore.canTrustLibrary = { CompressionJournal.canReadLibrary(.authorized) }
                let full = LargeFilesViewModel()
                await full.load(fetchAssets: { assets })
                XCTAssertEqual(full.selectedIds, saved)
            }
        }
    }

    func testBlurryDiagnosticCountsSurviveIndependentSaveAndRestoreCycles() async {
        defer { ScanResults.resetForTesting() }
        let asset = savedAsset("survivor")
        for supportsSmudge in [false, true] {
            for screenshots in [0, 3] {
                for analysis in [0, 5] {
                    for smudges in [0, 7] {
                        let first = BlurryPhotosViewModel(loadSavedAssets: { _ in [asset.id: asset] })
                        let saved = BlurryPhotosViewModel.SavedScan(
                            scannedAt: Date(timeIntervalSince1970: 100), photos: [
                                .init(id: asset.id, blurScore: 0.8, luminance: 0.4,
                                      categories: [.blurry], smudgeConfidence: nil, modified: nil)
                            ], supportsLensSmudge: supportsSmudge, skippedScreenshotCount: screenshots,
                            skippedAnalysisCount: analysis, skippedSmudgeCount: smudges
                        )
                        SavedScanStore.save(saved, name: BlurryPhotosViewModel.savedName, stamp: first.sensitivity.rawValue)
                        // Installing analyzedPhotos on a completed model persists the tool's own SavedScan.
                        for model in [first, BlurryPhotosViewModel(loadSavedAssets: { _ in [asset.id: asset] })] {
                            await model.restoreSavedScan()
                            XCTAssertEqual(model.analyzedPhotos.map(\.id), [asset.id])
                            XCTAssertEqual(model.supportsLensSmudge, supportsSmudge)
                            XCTAssertEqual(model.skippedScreenshotCount, screenshots)
                            XCTAssertEqual(model.skippedAnalysisCount, analysis)
                            XCTAssertEqual(model.skippedSmudgeCount, smudges)
                        }
                    }
                }
            }
        }
    }

    func testSmartRestoreKeepsOnlyPhotosAndPicksWithinTheModificationDateTolerance() async {
        defer { ScanResults.resetForTesting() }
        let probes: [(Int?, Int?, Bool)] = [
            (nil, nil, true), (nil, 0, false), (0, nil, false), (0, 0, true),
            (0, 250, true), (0, -999, true), (0, 999, true), (0, -1_001, false), (0, 1_001, false)
        ]
        let picks: [Set<String>] = [[], ["0", "2", "4", "6", "8"], Set(probes.indices.map(String.init))]
        for origin in [Date(timeIntervalSinceReferenceDate: 0), Date(timeIntervalSince1970: 1_700_000_000)] {
            func date(_ microseconds: Int?) -> Date? {
                microseconds.map { origin.addingTimeInterval(Double($0) / 1_000_000) }
            }
            for savedPicks in picks {
                let model = SmartCategoriesViewModel()
                let photos = probes.enumerated().map { index, entry in
                    SmartCategoriesViewModel.SavedPhoto(id: String(index), categories: [.memes],
                        contentLabels: ["score": Float(index)], wasAnalyzed: true, modified: date(entry.0))
                }
                let live = Dictionary(uniqueKeysWithValues: probes.enumerated().map { index, entry in
                    (String(index), savedAsset(String(index), modified: date(entry.1)))
                })
                let scan = SmartCategoriesViewModel.SavedScan(scannedAt: origin, photos: photos,
                                                               skippedAnalysisCount: 0, analyzedPhotoCount: photos.count)
                let name = SmartCategoriesViewModel.savedName
                SavedScanStore.save(scan, name: name, stamp: model.sensitivity.rawValue)
                SavedScanStore.saveSelection(savedPicks, name: name)
                await model.restoreSavedScan { _ in live }
                let expected = Set(probes.indices.filter { probes[$0].2 }.map(String.init))
                XCTAssertEqual(Set(model.categorizedPhotos.map(\.id)), expected)
                XCTAssertEqual(model.selectedIds, savedPicks.intersection(expected))
                for restored in model.categorizedPhotos {
                    XCTAssertEqual(restored.categories, [.memes])
                    XCTAssertEqual(restored.contentLabels["score"], Int(restored.id).map { Float($0) })
                }
            }
        }
    }
}
