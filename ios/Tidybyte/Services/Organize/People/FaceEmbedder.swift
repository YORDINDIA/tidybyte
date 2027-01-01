import CoreGraphics
import Foundation
import Vision

/// One eligible face in one photo, as the people index stores it.
struct FaceRecord: Equatable, Sendable {
    /// Vision's normalized bounding box. Origin at the bottom left.
    let box: CGRect
    /// Vision capture quality, 0 to 1.
    let quality: Float
    /// Image feature print of the margin crop, 768 values.
    let vector: [Float16]
}

/// Finds faces in one photo and computes a feature print for each eligible face.
/// Vision runs on the device only. Nothing here touches the network.
enum FaceEmbedder {
    /// Written with every scanned photo. A photo scanned with another revision is scanned again.
    static let revision = 1
    static let vectorLength = 768
    /// Capture quality floor. Measured in the research spike; needs device calibration.
    static let minimumQuality: Float = 0.4
    /// Face width as a fraction of the image width.
    static let minimumWidth: CGFloat = 0.05
    /// Crop side as a multiple of the face's longer edge.
    static let cropMargin: CGFloat = 1.6
    /// Longest edge of the photo the scan decodes. Small faces are dropped by `minimumWidth` anyway.
    static let analysisEdge = 1024

    static func isEligible(quality: Float, width: CGFloat) -> Bool {
        quality >= minimumQuality && width >= minimumWidth
    }

    /// One record per eligible face, in Vision's order. Empty when Vision finds no face or fails.
    static func analyze(_ image: CGImage) -> [FaceRecord] {
        let detect = VNDetectFaceRectanglesRequest()
        detect.revision = VNDetectFaceRectanglesRequestRevision3
        let handler = VNImageRequestHandler(cgImage: image, options: [:])
        do {
            try handler.perform([detect])
        } catch {
            AppLog.vision.error("Face detection failed: \(error.localizedDescription, privacy: .public)")
            return []
        }
        let faces = detect.results ?? []
        guard !faces.isEmpty else { return [] }

        let quality = VNDetectFaceCaptureQualityRequest()
        quality.inputFaceObservations = faces
        do {
            try handler.perform([quality])
        } catch {
            AppLog.vision.error("Face quality failed: \(error.localizedDescription, privacy: .public)")
            return []
        }
        let scored = quality.results ?? []

        var records: [FaceRecord] = []
        for face in faces {
            let value = scored.first { $0.uuid == face.uuid }?.faceCaptureQuality ?? face.faceCaptureQuality
            guard let score = value,
                  isEligible(quality: score, width: face.boundingBox.width),
                  let crop = crop(image, to: cropRect(box: face.boundingBox, width: image.width, height: image.height)),
                  let vector = featurePrint(of: crop) else { continue }
            records.append(FaceRecord(box: face.boundingBox, quality: score, vector: vector))
        }
        return records
    }

    /// The face plus its margin, in pixels with the origin at the top left, clipped to the image.
    static func cropRect(box: CGRect, width: Int, height: Int) -> CGRect {
        let w = CGFloat(width)
        let h = CGFloat(height)
        let face = CGRect(x: box.minX * w, y: (1 - box.maxY) * h, width: box.width * w, height: box.height * h)
        let side = cropMargin * max(face.width, face.height)
        let square = CGRect(x: face.midX - side / 2, y: face.midY - side / 2, width: side, height: side)
        return square.intersection(CGRect(x: 0, y: 0, width: w, height: h)).integral
    }

    private static func crop(_ image: CGImage, to rect: CGRect) -> CGImage? {
        guard rect.width >= 1, rect.height >= 1 else { return nil }
        return image.cropping(to: rect)
    }

    private static func featurePrint(of image: CGImage) -> [Float16]? {
        let request = VNGenerateImageFeaturePrintRequest()
        request.revision = VNGenerateImageFeaturePrintRequestRevision2
        do {
            try VNImageRequestHandler(cgImage: image, options: [:]).perform([request])
        } catch {
            return nil
        }
        guard let observation = request.results?.first,
              observation.elementType == .float,
              observation.elementCount == vectorLength,
              observation.data.count >= vectorLength * MemoryLayout<Float>.size else { return nil }
        let vector = observation.data.withUnsafeBytes { raw in
            // `Data` gives no alignment guarantee, so read each value unaligned.
            (0..<vectorLength).map { Float16(raw.loadUnaligned(fromByteOffset: $0 * MemoryLayout<Float>.size, as: Float.self)) }
        }
        // A value past the Float16 range becomes infinite, and no distance to it is usable.
        return vector.allSatisfy(\.isFinite) ? vector : nil
    }
}
