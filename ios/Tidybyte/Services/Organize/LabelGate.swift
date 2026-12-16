import Vision

/// One classification label, as the gate reads it. `VNClassificationObservation`
/// conforms. Tests use a fake.
protocol LabelObservation {
    var identifier: String { get }
    var confidence: Float { get }
    var hasPrecisionRecallCurve: Bool { get }
    func hasMinimumPrecision(_ precision: Float, forRecall recall: Float) -> Bool
}

extension VNClassificationObservation: LabelObservation {}

/// Turns one photo's labels into category scores (rule c).
///
/// A label counts when it passes the precision-recall test, or when it is a
/// mapped leaf at 0.50 or more. Without a curve, the category floor applies.
enum LabelGate {
    static let curvePrecision: Float = 0.8
    static let curveRecall: Float = 0.3
    static let leafConfidence: Float = 0.50
    static let fallbackConfidence: Float = 0.30

    /// Category key to the highest confidence of a passing label.
    /// Covers every table entry, enabled or not.
    static func scores<Observation: LabelObservation>(for observations: [Observation]) -> [String: Float] {
        var scores: [String: Float] = [:]
        var highest: [String: Float] = [:]
        for observation in observations {
            highest[observation.identifier] = max(highest[observation.identifier] ?? 0, observation.confidence)
            guard let index = TaxonomyTable.categoryIndexByVisionId[observation.identifier] else { continue }
            let category = TaxonomyTable.categories[index]
            guard passes(observation, category: category) else { continue }
            scores[category.key] = max(scores[category.key] ?? 0, observation.confidence)
        }

        // Ball sports: a generic ball and a generic sport, with no enabled specific sport.
        // A disabled sport category does not count, so its label cannot hide a ball photo.
        let specificSportMatched = TaxonomyTable.categories.contains {
            $0.isEnabled && $0.key.hasPrefix("sport_") && scores[$0.key] != nil
        }
        if !specificSportMatched {
            for category in TaxonomyTable.categories where !category.fallbackIds.isEmpty {
                let weakest = category.fallbackIds.map { highest[$0] ?? 0 }.min() ?? 0
                if weakest >= fallbackConfidence {
                    scores[category.key] = weakest
                }
            }
        }
        return scores
    }

    private static func passes<Observation: LabelObservation>(_ observation: Observation, category: TaxonomyCategory) -> Bool {
        guard observation.hasPrecisionRecallCurve else {
            return observation.confidence >= category.floor
        }
        if observation.hasMinimumPrecision(curvePrecision, forRecall: curveRecall) {
            return true
        }
        return TaxonomyTable.isMappedLeaf(observation.identifier) && observation.confidence >= leafConfidence
    }
}
