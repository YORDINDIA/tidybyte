import CoreGraphics
import XCTest
@testable import Tidybyte

/// Face filters and crop geometry. No face fixture exists in the repo, so the
/// 768-value vector check is not run here. Synthetic images contain no face.
final class FaceEmbedderTests: XCTestCase {
    func testFacesBelowQualityOrWidthAreIneligible() {
        XCTAssertFalse(FaceEmbedder.isEligible(quality: 0.39, width: 0.2))
        XCTAssertTrue(FaceEmbedder.isEligible(quality: 0.4, width: 0.2))
        XCTAssertFalse(FaceEmbedder.isEligible(quality: 0.9, width: 0.049))
        XCTAssertTrue(FaceEmbedder.isEligible(quality: 0.9, width: 0.05))
    }

    func testCropIsCenteredOnTheFace() {
        // Vision box center (0.5, 0.5) is pixel (500, 500) in a 1000 px square.
        let rect = FaceEmbedder.cropRect(box: CGRect(x: 0.4, y: 0.4, width: 0.2, height: 0.2), width: 1_000, height: 1_000)

        XCTAssertEqual(rect.midX, 500, accuracy: 1)
        XCTAssertEqual(rect.midY, 500, accuracy: 1)
        XCTAssertEqual(rect.width, FaceEmbedder.cropMargin * 200, accuracy: 1)
    }

    func testCropUsesTopLeftOriginForVisionBox() {
        // Vision y is up. A box centered at y 0.6 is 400 px from the top of a 1000 px image.
        let rect = FaceEmbedder.cropRect(box: CGRect(x: 0.2, y: 0.5, width: 0.2, height: 0.2), width: 1_000, height: 1_000)

        XCTAssertEqual(rect.midX, 300, accuracy: 1)
        XCTAssertEqual(rect.midY, 400, accuracy: 1)
    }

    func testCropIsClippedToTheImage() {
        let rect = FaceEmbedder.cropRect(box: CGRect(x: 0.0, y: 0.4, width: 0.2, height: 0.2), width: 1_000, height: 1_000)

        XCTAssertGreaterThanOrEqual(rect.minX, 0)
        XCTAssertGreaterThanOrEqual(rect.minY, 0)
        XCTAssertLessThanOrEqual(rect.maxX, 1_000)
        XCTAssertLessThanOrEqual(rect.maxY, 1_000)
    }

    func testBlankPhotoHasNoFaces() throws {
        let context = try XCTUnwrap(CGContext(
            data: nil, width: 512, height: 512, bitsPerComponent: 8, bytesPerRow: 0,
            space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
        context.setFillColor(CGColor(red: 0.8, green: 0.8, blue: 0.8, alpha: 1))
        context.fill(CGRect(x: 0, y: 0, width: 512, height: 512))
        let image = try XCTUnwrap(context.makeImage())

        XCTAssertEqual(FaceEmbedder.analyze(image), [])
    }
}
