import Photos
import XCTest
@testable import Tidybyte

extension SavedScanStoreTests {
    func testTextRestoreRechecksLiveEligibilityAndSelectsOnlyVisibleSavedPicks() async {
        defer { ScanResults.resetForTesting() }
        let now = Date.now
        let modified = Date(timeIntervalSinceReferenceDate: 1000)
        let name = TextPhotosViewModel.savedName
        var savedRows = [String: TextPhotosViewModel.SavedPhoto]()
        var library = [String: AssetSummary]()
        var eligibleDays = [String: Int]()
        for daysBack: Int? in [nil, 1, 20, 60, 180, 800] {
            for mask in 0..<32 {
                let index = savedRows.count
                let id = "text-\(index)"
                let present = mask & 1 != 0, unchanged = mask & 2 != 0
                let favorite = mask & 4 != 0, screenshot = mask & 8 != 0, live = mask & 16 != 0
                savedRows[id] = .init(characterCount: 80 + index, modified: modified)
                if present {
                    library[id] = AssetSummary(
                        id: id, mediaType: .photo, creationDate: daysBack.map { now.addingTimeInterval(Double(-$0) * 86_400) },
                        modificationDate: unchanged ? modified : modified.addingTimeInterval(30),
                        pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 120,
                        filename: id, isFavorite: favorite, isBurst: false, burstIdentifier: nil,
                        isLivePhoto: live, isScreenshot: screenshot, isLocallyAvailable: true
                    )
                }
                if present, unchanged, !favorite, !screenshot, let daysBack, daysBack >= 14 {
                    eligibleDays[id] = daysBack
                }
            }
        }

        let ids = savedRows.keys.sorted()
        // All example dates lie well away from the calendar month and year boundaries.
        let ages: [(TextPhotoAge, Int)] = [(.twoWeeks, 14), (.oneMonth, 30), (.threeMonths, 90), (.oneYear, 365)]
        for (age, days) in ages {
            let visible = Set(eligibleDays.filter { $0.value >= days }.keys)
            for picks in [Set<String>(), Set(ids), Set(ids.indices.filter { $0.isMultiple(of: 2) }.map { ids[$0] }),
                          Set(ids.indices.filter { $0 % 3 == 1 }.map { ids[$0] })] {
                SavedScanStore.save(TextPhotosViewModel.SavedScan(scannedAt: now, age: age, photos: savedRows), name: name)
                SavedScanStore.saveSelection(picks, name: name)
                let model = TextPhotosViewModel()
                var lookups = 0
                await model.restoreSavedScan { requested in
                    lookups += 1
                    XCTAssertEqual(Set(requested), Set(ids))
                    return library
                }
                XCTAssertEqual(lookups, 1)
                XCTAssertEqual(model.scanState, .completed)
                XCTAssertEqual(model.age, age)
                XCTAssertEqual(Set(model.photos.map(\.id)), Set(eligibleDays.keys))
                XCTAssertEqual(Set(model.visiblePhotos.map(\.id)), visible)
                XCTAssertEqual(model.selectedIds, picks.intersection(visible))
                for photo in model.photos {
                    XCTAssertEqual(photo.characterCount, savedRows[photo.id]?.characterCount)
                    XCTAssertEqual(photo.asset.isLivePhoto, library[photo.id]?.isLivePhoto)
                }
            }
        }
    }
}

final class TextPhotoFetchPropertyTests: XCTestCase {
    func testTextPhotoFetchOptionsExcludeIneligibleAssetsBeforeSummaries() throws {
        let cutoff = Date(timeIntervalSinceReferenceDate: 10_000)
        let options = PhotoLibraryService.shared.textPhotoFetchOptions(takenOnOrBefore: cutoff)
        XCTAssertTrue(options.includeAllBurstAssets)
        let predicate = try XCTUnwrap(options.predicate)
        let subtypes: [PHAssetMediaSubtype] = [[], .photoLive, .photoScreenshot, [.photoLive, .photoScreenshot]]
        for kind in [PHAssetMediaType.image, .video, .audio] {
            for offset: TimeInterval in [-60, 0, 60] {
                for favorite in [false, true] {
                    for subtype in subtypes {
                        let metadata: NSDictionary = [
                            "mediaType": kind.rawValue, "creationDate": cutoff.addingTimeInterval(offset),
                            "favorite": favorite, "mediaSubtypes": subtype.rawValue
                        ]
                        let shouldRead = kind == .image && offset <= 0 && !favorite && !subtype.contains(.photoScreenshot)
                        XCTAssertEqual(predicate.evaluate(with: metadata), shouldRead,
                                       "\(kind.rawValue), \(offset), favorite \(favorite), subtype \(subtype.rawValue)")
                    }
                }
            }
        }
    }
}
