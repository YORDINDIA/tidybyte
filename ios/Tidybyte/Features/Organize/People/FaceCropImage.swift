import SwiftUI
import UIKit

/// Places a face in a square crop. The face sits at the center, and the square
/// is filled where the photo ends.
enum FaceCropGeometry {
    /// Where the whole photo goes in a square of `side` points, so that the face's
    /// center lands on the square's center. `box` is Vision's normalized box.
    static func photoRect(box: CGRect, photoSize: CGSize, side: CGFloat) -> CGRect {
        let faceSide = FaceEmbedder.cropMargin * max(box.width * photoSize.width, box.height * photoSize.height)
        let scale = side / faceSide
        let centerX = box.midX * photoSize.width
        let centerY = (1 - box.midY) * photoSize.height
        return CGRect(x: side / 2 - centerX * scale, y: side / 2 - centerY * scale,
                      width: photoSize.width * scale, height: photoSize.height * scale)
    }
}

/// Crops faces from the library. Each photo is decoded once, at the smallest size that gives its faces
/// crops of `minimumCropPixels`, and every face in it is cropped from that decode.
@MainActor
final class FaceCropStore {
    typealias LoadPhoto = @Sendable (_ assetId: String, _ longEdge: Int) async -> CGImage?

    static let shared = FaceCropStore(loadPhoto: FaceCropStore.loadFromLibrary)

    /// The photo at `longEdge` pixels. nil when only iCloud has it.
    nonisolated private static func loadFromLibrary(_ assetId: String, _ longEdge: Int) async -> CGImage? {
        await PhotoLibraryService.shared.loadAnalysisImage(for: assetId, targetSize: CGSize(width: longEdge, height: longEdge))?.cgImage
    }
    /// Crops are drawn at this size in points, then scaled by the screen.
    static let side: CGFloat = 240
    /// The smallest face crop, in pixels, that a decode size is chosen for.
    static let minimumCropPixels: CGFloat = 160
    /// Decoded photos kept at once. Bounds the memory.
    private static let photoLimit = 12

    private let loadPhoto: LoadPhoto
    private var photos: [String: CGImage] = [:]
    /// Decodes in progress, so faces of one photo shown together share one decode.
    private var loading: [String: (edge: Int, task: Task<CGImage?, Never>)] = [:]

    init(loadPhoto: @escaping LoadPhoto) {
        self.loadPhoto = loadPhoto
    }

    /// The face cropped with its margin. nil when the photo is only in iCloud.
    func crop(for face: FaceItem) async -> UIImage? {
        guard let photo = await image(for: face.assetId, longEdge: Self.decodeEdge(for: face.box)) else { return nil }
        return Self.render(photo, box: face.box, side: Self.side)
    }

    /// The photo with a long edge of at least `longEdge` pixels. A decode that is big enough is reused.
    private func image(for assetId: String, longEdge: Int) async -> CGImage? {
        if let cached = photos[assetId], max(cached.width, cached.height) >= longEdge { return cached }
        if let running = loading[assetId], running.edge >= longEdge { return await running.task.value }
        let loadPhoto = loadPhoto
        let task = Task { await loadPhoto(assetId, longEdge) }
        loading[assetId] = (longEdge, task)
        let image = await task.value
        if loading[assetId]?.task == task { loading[assetId] = nil }
        if let image {
            if photos.count >= Self.photoLimit { photos.removeAll() }
            photos[assetId] = image
        }
        return image
    }

    /// The long edge to decode a photo at, so the face's crop is at least `minimumCropPixels` wide.
    /// Capped at the analysis size. shortcut: a face under about 2% of the frame gets a smaller crop, because a
    /// larger decode costs more memory than the crop gains. Non-square photos may crop a little smaller than this.
    static func decodeEdge(for box: CGRect) -> Int {
        let fraction = max(box.width, box.height)
        guard fraction > 0 else { return FaceEmbedder.analysisEdge }
        let edge = (minimumCropPixels / (FaceEmbedder.cropMargin * fraction)).rounded(.up)
        return Int(min(CGFloat(FaceEmbedder.analysisEdge), edge))
    }

    static func render(_ photo: CGImage, box: CGRect, side: CGFloat) -> UIImage {
        let rect = FaceCropGeometry.photoRect(box: box, photoSize: CGSize(width: photo.width, height: photo.height), side: side)
        return UIGraphicsImageRenderer(size: CGSize(width: side, height: side)).image { _ in
            UIColor.systemGray5.setFill()
            UIRectFill(CGRect(x: 0, y: 0, width: side, height: side))
            UIImage(cgImage: photo).draw(in: rect)
        }
    }
}

/// One face as a circle. Bare: no border, no shadow.
struct FaceCropView: View {
    let face: FaceItem
    let crop: @MainActor @Sendable (FaceItem) async -> UIImage?
    @State private var image: UIImage?

    var body: some View {
        Circle()
            .fill(Color.cardSurface)
            .overlay {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .scaledToFill()
                }
            }
            .clipShape(Circle())
            .aspectRatio(1, contentMode: .fit)
            .task(id: face.key) {
                image = await crop(face)
            }
            .accessibilityHidden(true)
    }
}
