import Vision
import CoreGraphics

/// What Organize keeps from one photo's Vision pass. Vision observations never
/// leave the pass, so the result is plain, `Sendable` data.
struct OrganizeVisionResult: Sendable, Equatable {
    var succeeded: Bool
    /// Gated category scores from `LabelGate`. Only categories that matched are present.
    var categoryScores: [String: Float]
    /// Labels with confidence 0.10 or more, at most 12 of them.
    var topLabels: [String: Float]
    /// Screenshots only: recognized lines, fast mode, no language correction.
    var recognizedText: [String]

    static let failed = OrganizeVisionResult(succeeded: false, categoryScores: [:], topLabels: [:], recognizedText: [])

    /// The result for one photo's Vision output. A nil list means Vision returned no
    /// results for that request, so the photo failed. It is not a photo with no labels.
    static func make<Observation: LabelObservation>(classifications: [Observation]?, recognizedText: [String]?,
                                                   isScreenshot: Bool) -> OrganizeVisionResult {
        guard let observations = classifications, !(isScreenshot && recognizedText == nil) else { return .failed }
        let top = observations
            .filter { $0.confidence >= 0.10 }
            .sorted { $0.confidence > $1.confidence }
            .prefix(12)
        return OrganizeVisionResult(
            succeeded: true,
            categoryScores: LabelGate.scores(for: observations),
            topLabels: Dictionary(top.map { ($0.identifier, $0.confidence) }, uniquingKeysWith: max),
            recognizedText: recognizedText ?? [])
    }
}

/// Organize's per-photo Vision pass. A protocol, so the pipeline can run in tests
/// without Vision.
protocol OrganizeVisionAnalyzing: Sendable {
    func analyze(_ image: CGImage, isScreenshot: Bool) -> OrganizeVisionResult
}

extension VisionAnalysisService: OrganizeVisionAnalyzing {
    /// Runs on the caller's thread and touches no actor state, so parallel
    /// workers do not queue behind this actor. Classification is pinned to
    /// revision 2 (1,303 labels), so the table and the stored labels do not change
    /// with the OS. Smart Categories' `classifyImageContent` pins the same revision.
    nonisolated func analyze(_ image: CGImage, isScreenshot: Bool) -> OrganizeVisionResult {
        let classify = VNClassifyImageRequest()
        classify.revision = VNClassifyImageRequestRevision2
        let text = VNRecognizeTextRequest()
        text.recognitionLevel = .fast
        text.usesLanguageCorrection = false
        var requests: [VNRequest] = [classify]
        if isScreenshot { requests.append(text) }

        do {
            try VNImageRequestHandler(cgImage: image, options: [:]).perform(requests)
        } catch {
            AppLog.vision.error("Organize analysis failed: \(error.localizedDescription, privacy: .public)")
            return .failed
        }

        let lines: [String]? = isScreenshot ? text.results?.compactMap { observation -> String? in
            guard let candidate = observation.topCandidates(1).first, candidate.confidence >= 0.5 else { return nil }
            return candidate.string
        } : []
        return .make(classifications: classify.results, recognizedText: lines, isScreenshot: isScreenshot)
    }
}
