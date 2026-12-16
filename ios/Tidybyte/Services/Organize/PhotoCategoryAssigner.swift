import Foundation

/// The album categories for one photo. Nil means no category.
struct CategoryAssignment: Equatable, Sendable {
    var primary: String?
    var secondary: String?

    static let none = CategoryAssignment(primary: nil, secondary: nil)
}

/// Picks at most one primary and one secondary category from category scores.
struct PhotoCategoryAssigner: Sendable {
    static let secondaryConfidence: Float = 0.60
    /// Vision copies a child's confidence onto its parent. So an ancestor in
    /// another category ties with the child exactly. A tie is one subject, not a second one.
    static let tieTolerance: Float = 0.001

    /// The OS major version. Injected so tests can run both sides of the iOS 18 gate.
    let osMajorVersion: Int

    init(osMajorVersion: Int = ProcessInfo.processInfo.operatingSystemVersion.majorVersion) {
        self.osMajorVersion = osMajorVersion
    }

    /// Screenshots never get a label category.
    func assign(scores: [String: Float], isScreenshot: Bool,
                categories: [TaxonomyCategory] = TaxonomyTable.categories) -> CategoryAssignment {
        guard !isScreenshot else { return .none }
        let ranked = categories
            .filter(isAssignable)
            .compactMap { category -> (category: TaxonomyCategory, score: Float)? in
                scores[category.key].map { (category, $0) }
            }
            .sorted { lhs, rhs in
                if lhs.score != rhs.score { return lhs.score > rhs.score }
                let lhsIds = lhs.category.visionIds.count + lhs.category.fallbackIds.count
                let rhsIds = rhs.category.visionIds.count + rhs.category.fallbackIds.count
                if lhsIds != rhsIds { return lhsIds < rhsIds }
                return lhs.category.key < rhs.category.key
            }
        guard let primary = ranked.first else { return .none }
        // A tied candidate is skipped, so a later candidate with a lower score can still qualify.
        let secondary = ranked.dropFirst().first {
            $0.score >= Self.secondaryConfidence && abs($0.score - primary.score) > Self.tieTolerance
        }
        return CategoryAssignment(primary: primary.category.key, secondary: secondary?.category.key)
    }

    /// Enabled, not an umbrella, not secondary-only, not opt-in, and allowed on this OS.
    func isAssignable(_ category: TaxonomyCategory) -> Bool {
        category.isEnabled
            && !category.flags.contains(.umbrella)
            && !category.flags.contains(.secondaryOnly)
            && !category.flags.contains(.optIn)
            && (!category.flags.contains(.iOS17Only) || osMajorVersion < 18)
    }
}
