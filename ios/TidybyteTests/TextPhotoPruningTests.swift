import Photos
import XCTest
@testable import Tidybyte

@MainActor
final class TextPhotoPruningTests: XCTestCase {
    func testPruneKeepsPhotosAndPicksUnlessAccessIsFullBeforeAndAfterLookup() async {
        let statuses: [PHAuthorizationStatus] = [.authorized, .limited, .denied, .restricted, .notDetermined]
        let ids = ["a", "b", "c"]
        let photos = ids.map { id in
            let asset = AssetSummary(
                id: id, mediaType: .photo, creationDate: .distantPast, modificationDate: nil,
                pixelWidth: 1, pixelHeight: 1, duration: 0, fileSize: 1, filename: nil,
                isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                isScreenshot: false, isLocallyAvailable: true
            )
            return TextPhoto(id: id, asset: asset, characterCount: 90)
        }
        defer { ScanResults.resetForTesting() }

        for before in statuses {
            for after in statuses {
                for mask in 0..<(1 << ids.count) {
                    let present = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
                    let vm = TextPhotosViewModel()
                    vm.photos = photos
                    vm.selectAll()
                    vm.scanState = .completed

                    var status = before
                    var lookups = 0
                    await vm.pruneDeleted { known in
                        await CleanupDeletion.vanishedIds(among: known, readAuthorization: { status }, existingIds: { requested in
                            lookups += 1
                            XCTAssertEqual(Set(requested), Set(ids))
                            status = after
                            return present
                        })
                    }

                    let survivors = before == .authorized && after == .authorized ? present : Set(ids)
                    let scenario = "access \(before.rawValue) → \(after.rawValue), presence \(mask)"
                    XCTAssertEqual(lookups, before == .authorized ? 1 : 0, scenario)
                    XCTAssertEqual(vm.photos.map(\.id), ids.filter(survivors.contains), scenario)
                    XCTAssertEqual(vm.visiblePhotos.map(\.id), ids.filter(survivors.contains), scenario)
                    XCTAssertEqual(vm.selectedIds, survivors, scenario)
                }
            }
        }
    }
}
