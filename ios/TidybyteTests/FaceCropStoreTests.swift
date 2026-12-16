import CoreGraphics
import XCTest
@testable import Tidybyte

/// Crop sizing and the one-decode-per-photo cache. The photo loader is a fake, so no library is used.
@MainActor
final class FaceCropStoreTests: XCTestCase {
    /// Records each decode, so the cache can be checked.
    private actor Decodes {
        private(set) var edges: [Int] = []
        func record(_ edge: Int) { edges.append(edge) }
    }

    private func face(_ n: Int, asset: String, width: CGFloat) -> FaceItem {
        FaceItem(key: "f\(n)", assetId: asset, box: CGRect(x: 0.4, y: 0.4, width: width, height: width),
                 quality: 0.9, creationDate: nil, distance: nil)
    }

    func testDecodeEdgeGivesEveryCropAtLeastTheMinimum() {
        for width: CGFloat in [0.1, 0.25, 0.5] {
            let edge = FaceCropStore.decodeEdge(for: CGRect(x: 0, y: 0, width: width, height: width))
            let crop = FaceEmbedder.cropMargin * width * CGFloat(edge)
            XCTAssertGreaterThanOrEqual(crop, FaceCropStore.minimumCropPixels - 0.5, "face width \(width)")
            XCTAssertLessThanOrEqual(edge, FaceEmbedder.analysisEdge)
        }
    }

    func testTinyFaceIsCappedAtTheAnalysisSize() {
        XCTAssertEqual(FaceCropStore.decodeEdge(for: CGRect(x: 0, y: 0, width: 0.02, height: 0.02)), FaceEmbedder.analysisEdge)
    }

    func testFacesOfOnePhotoShareOneDecode() async {
        let decodes = Decodes()
        let store = FaceCropStore { assetId, edge in
            await decodes.record(edge)
            return blankImage(edge)
        }

        let first = await store.crop(for: face(1, asset: "p1", width: 0.3))
        let second = await store.crop(for: face(2, asset: "p1", width: 0.3))

        XCTAssertNotNil(first)
        XCTAssertNotNil(second)
        let edges = await decodes.edges
        XCTAssertEqual(edges.count, 1)
    }

    func testSmallerFaceOfTheSamePhotoDecodesLarger() async {
        let decodes = Decodes()
        let store = FaceCropStore { _, edge in
            await decodes.record(edge)
            return blankImage(edge)
        }

        _ = await store.crop(for: face(1, asset: "p1", width: 0.3))
        _ = await store.crop(for: face(2, asset: "p1", width: 0.1))

        let edges = await decodes.edges
        XCTAssertEqual(edges, [FaceCropStore.decodeEdge(for: CGRect(x: 0, y: 0, width: 0.3, height: 0.3)),
                               FaceCropStore.decodeEdge(for: CGRect(x: 0, y: 0, width: 0.1, height: 0.1))])
    }
}

/// A plain image of `edge` pixels on each side.
private func blankImage(_ edge: Int) -> CGImage? {
    CGContext(data: nil, width: edge, height: edge, bitsPerComponent: 8, bytesPerRow: 0,
              space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)?.makeImage()
}
