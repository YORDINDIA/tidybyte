import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class ComparisonPhotoResizeTests: XCTestCase {
    private func image(_ size: CGSize) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in }
    }

    func testResizingRefitsOneComparisonDecodeBeforeAndAfterItArrives() async {
        let frames = [CGSize(width: 466, height: 678), CGSize(width: 669, height: 951),
                      CGSize(width: 1024, height: 744)]
        for pixels in [CGSize(width: 768, height: 1024), CGSize(width: 1024, height: 768)] {
            let decoded = image(pixels)
            for start in frames {
                for end in frames {
                    for decodeFirst in [false, true] {
                        let view = CenteringScrollView()
                        view.configure()
                        let coordinator = ZoomableImageView.Coordinator()
                        let page = ZoomableImageView(assetId: "comparison", photoService: .shared)
                        var reads: [CGSize] = []
                        func update() {
                            page.update(view, coordinator: coordinator) { id, size in
                                XCTAssertEqual(id, "comparison")
                                reads.append(size)
                                return decoded
                            }
                        }
                        update() // Initial bounds are still zero.
                        if decodeFirst { await coordinator.loadTask?.value }
                        let midway = CGSize(width: (start.width + end.width) / 2,
                                            height: (start.height + end.height) / 2)
                        for frame in [start, midway, end] {
                            view.frame = CGRect(origin: .zero, size: frame)
                            view.setNeedsLayout()
                            view.layoutIfNeeded()
                            update()
                        }
                        await coordinator.loadTask?.value
                        view.layoutIfNeeded()
                        XCTAssertEqual(reads, [CGSize(width: 2048, height: 2048)])
                        XCTAssertTrue(view.imageView.image === decoded)
                        let fit = min(end.width / pixels.width, end.height / pixels.height)
                        XCTAssertEqual(view.zoomScale, fit, accuracy: 0.001)
                    }
                }
            }
        }
    }

    func testCancelledComparisonDecodeCannotReplaceOrClearTheCurrentImage() async {
        let old = image(CGSize(width: 12, height: 8))
        let fresh = image(CGSize(width: 8, height: 12))
        for laterIDs in [[], ["b"], ["b", "a"]] as [[String]] {
            for staleResult in [nil, old] {
                let view = CenteringScrollView()
                view.configure()
                let coordinator = ZoomableImageView.Coordinator()
                let page = ZoomableImageView(assetId: "a", photoService: .shared)
                page.update(view, coordinator: coordinator) { _, _ in
                    if laterIDs.isEmpty {
                        ZoomableImageView.dismantleUIView(view, coordinator: coordinator)
                    } else {
                        for id in laterIDs {
                            let next = ZoomableImageView(assetId: id, photoService: .shared)
                            next.update(view, coordinator: coordinator) { _, _ in fresh }
                        }
                        await coordinator.loadTask?.value
                    }
                    XCTAssertTrue(Task.isCancelled)
                    return staleResult // A provider may still deliver a cancelled request.
                }
                let original = coordinator.loadTask
                await original?.value
                if laterIDs.isEmpty {
                    XCTAssertNil(view.imageView.image)
                } else {
                    XCTAssertTrue(view.imageView.image === fresh)
                }
            }
        }
    }
}
