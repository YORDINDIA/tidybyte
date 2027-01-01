import UIKit
import XCTest
@testable import Tidybyte

/// Limits on how much decoded image data a screen can hold, and the handling
/// of photos that PhotoKit does not allow the app to delete.
@MainActor
final class ImageMemoryAndEditGuardTests: XCTestCase {

    // MARK: - Pixel target

    func testATargetBelowThePhotoIsUnchanged() {
        let card = CGSize(width: 1110, height: 1800)
        let photo = CGSize(width: 4032, height: 3024)
        XCTAssertEqual(PhotoLibraryService.pixelTarget(requested: card, assetPixels: photo, contentMode: .aspectFit), card)
        XCTAssertEqual(PhotoLibraryService.pixelTarget(requested: card, assetPixels: photo, contentMode: .aspectFill), card)
    }

    func testASmallPhotoIsNeverUpscaled() {
        let target = PhotoLibraryService.pixelTarget(
            requested: CGSize(width: 1000, height: 2000), assetPixels: CGSize(width: 500, height: 500), contentMode: .aspectFit)
        // Same aspect as the request; the photo fits it at its own size.
        XCTAssertEqual(target, CGSize(width: 500, height: 1000))

        let fill = PhotoLibraryService.pixelTarget(
            requested: CGSize(width: 1000, height: 2000), assetPixels: CGSize(width: 500, height: 500), contentMode: .aspectFill)
        XCTAssertEqual(fill, CGSize(width: 250, height: 500))
    }

    func testTheDecodeStopsAtTheLongestEdge() {
        let photo = CGSize(width: 8064, height: 6048)
        XCTAssertEqual(
            PhotoLibraryService.pixelTarget(requested: photo, assetPixels: photo, contentMode: .aspectFit),
            CGSize(width: 4096, height: 3072)
        )
        let panorama = CGSize(width: 16_000, height: 4_000)
        XCTAssertEqual(
            PhotoLibraryService.pixelTarget(requested: panorama, assetPixels: panorama, contentMode: .aspectFit),
            CGSize(width: 4096, height: 1024)
        )
    }

    func testUnknownSizesKeepTheRequest() {
        let card = CGSize(width: 1110, height: 1800)
        XCTAssertEqual(PhotoLibraryService.pixelTarget(requested: card, assetPixels: .zero, contentMode: .aspectFit), card)
        XCTAssertEqual(PhotoLibraryService.pixelTarget(requested: .zero, assetPixels: card, contentMode: .aspectFit), .zero)
    }

    // MARK: - Preview pager

    func testPagerIndexStaysInsideAShrinkingList() {
        XCTAssertEqual(PreviewPage.clampedIndex(2, count: 3), 2)
        XCTAssertEqual(PreviewPage.clampedIndex(2, count: 2), 1)
        XCTAssertEqual(PreviewPage.clampedIndex(0, count: 0), 0)
        XCTAssertEqual(PreviewPage.clampedIndex(-1, count: 3), 0)
    }

    func testOnlyTheVisiblePageAndItsNeighboursAreNear() {
        XCTAssertEqual((0..<7).filter { PreviewPage.isNear($0, current: 3) }, [2, 3, 4])
    }

    func testAFarPageDropsItsPhotoAndReloadsWhenNearAgain() async {
        let photo = UIGraphicsImageRenderer(size: CGSize(width: 8, height: 12)).image { _ in }
        let view = CenteringScrollView()
        view.configure()
        let coordinator = ZoomableImageView.Coordinator()
        var loads = 0
        func update(isActive: Bool) {
            ZoomableImageView(assetId: "a", photoService: .shared, isActive: isActive)
                .update(view, coordinator: coordinator) { _, _ in
                    loads += 1
                    return photo
                }
        }

        update(isActive: true)
        await coordinator.loadTask?.value
        XCTAssertTrue(view.imageView.image === photo)

        update(isActive: false)
        XCTAssertNil(view.imageView.image)
        XCTAssertEqual(loads, 1)

        // Leaving again before the reload lands must not bring the photo back.
        update(isActive: true)
        let cancelled = coordinator.loadTask
        update(isActive: false)
        await cancelled?.value
        XCTAssertNil(view.imageView.image)

        update(isActive: true)
        await coordinator.loadTask?.value
        XCTAssertTrue(view.imageView.image === photo)
    }

    /// The resting image is 2048 px, too few to judge sharpness at full zoom.
    func testZoomingInLoadsASharperImageAndZoomingOutDropsIt() async {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        func image(_ size: CGSize) -> UIImage {
            UIGraphicsImageRenderer(size: size, format: format).image { _ in }
        }
        let resting = image(CGSize(width: 80, height: 120))
        let sharp = image(CGSize(width: 160, height: 240))
        let view = CenteringScrollView()
        view.configure()
        view.frame = CGRect(x: 0, y: 0, width: 40, height: 60)
        let coordinator = ZoomableImageView.Coordinator()
        var requests: [CGFloat] = []
        ZoomableImageView(assetId: "a", photoService: .shared).update(view, coordinator: coordinator) { _, size in
            requests.append(size.width)
            return size.width > 2048 ? sharp : resting
        }
        await coordinator.loadTask?.value
        view.layoutIfNeeded()
        XCTAssertEqual(requests, [2048], "Nothing sharper is loaded at rest")
        let fit = view.zoomScale
        let frame = view.imageView.frame

        view.zoomScale = fit * 2
        view.scrollViewDidZoom(view)
        await coordinator.sharpTask?.value
        XCTAssertEqual(requests, [2048, PhotoLibraryService.maxDecodedEdge])
        XCTAssertTrue(view.imageView.image === sharp)
        view.setNeedsLayout()
        view.layoutIfNeeded()
        XCTAssertEqual(view.zoomScale, fit * 2, accuracy: 0.001, "The swap keeps the zoom")
        XCTAssertEqual(view.imageView.frame.width, frame.width * 2, accuracy: 0.001)

        view.zoomScale = fit
        view.scrollViewDidZoom(view)
        XCTAssertTrue(view.imageView.image === resting)
    }

    // MARK: - Photos that cannot be deleted

    func testRefusedPhotosAreNeverTriedAndCountAsFailed() async {
        let tried = LockedValue<[String]>([])
        do {
            _ = try await PhotoLibraryService.retryDeletions(
                present: ["a", "b", "synced"], alreadyAbsent: ["old"], refused: ["synced"]
            ) { chunk in
                tried.withValue { $0 += chunk }
                return Set(chunk)
            }
            XCTFail("expected a partial deletion")
        } catch PhotoServiceError.partialDeletion(let succeeded, let failed, let absent) {
            XCTAssertEqual(succeeded, ["a", "b"])
            XCTAssertEqual(failed, 1)
            XCTAssertEqual(absent, ["old"])
        } catch {
            XCTFail("\(error)")
        }
        XCTAssertEqual(tried.withValue { $0 }, ["a", "b"])
    }

    func testAChunkThatLeavesOutARefusedPhotoIsNotTriedAgain() async {
        let chunks = LockedValue<[[String]]>([])
        do {
            _ = try await PhotoLibraryService.retryDeletions(present: ["a", "b", "c", "d"], alreadyAbsent: []) { chunk in
                chunks.withValue { $0.append(chunk) }
                guard chunk.contains("d") else { return Set(chunk) }
                throw PhotoServiceError.partialDeletion(succeededIds: ["c"], failedCount: 1)
            }
            XCTFail("expected a partial deletion")
        } catch PhotoServiceError.partialDeletion(let succeeded, let failed, let absent) {
            XCTAssertEqual(succeeded, ["a", "b", "c"])
            XCTAssertEqual(failed, 1)
            XCTAssertEqual(absent, [])
        } catch {
            XCTFail("\(error)")
        }
        XCTAssertEqual(chunks.withValue { $0 }, [["a", "b"], ["c", "d"]])
    }
}
