import Foundation

/// The per-photo inputs that candidate building needs.
struct LabelCandidatePhoto: Sendable {
    let id: String
    let createdAt: Date
    let assignment: CategoryAssignment
    /// Vision ids that passed the gate for this photo.
    let labelIds: [String]
    /// Set for screenshots only.
    let screenshotTopic: ScreenshotTopic?
}

/// Builds album candidates from per-photo category assignments.
enum LabelCandidates {
    /// No threshold was specified for screenshot topics. Reuses the table default.
    static let minimumScreenshotPhotos = TaxonomyTable.defaultMinPhotos
    static let topLabelCount = 3

    /// One candidate per label category that meets its `minPhotos`, and one per screenshot
    /// topic that meets `minimumScreenshotPhotos`. Largest first; ties sort by key.
    static func make(_ photos: [LabelCandidatePhoto]) -> [OrganizeCandidate] {
        var byCategory: [String: [LabelCandidatePhoto]] = [:]
        for photo in photos {
            for key in [photo.assignment.primary, photo.assignment.secondary].compactMap({ $0 }) {
                byCategory[key, default: []].append(photo)
            }
        }

        var candidates: [OrganizeCandidate] = []
        for category in TaxonomyTable.categories {
            guard let members = byCategory[category.key], members.count >= category.minPhotos else { continue }
            let ids = Set(category.visionIds + category.fallbackIds)
            var counts: [String: Int] = [:]
            for photo in members {
                for id in photo.labelIds where ids.contains(id) {
                    counts[id, default: 0] += 1
                }
            }
            let topLabels = counts
                .sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }
                .prefix(topLabelCount)
                .map(\.key)
            candidates.append(OrganizeCandidate(
                kind: category.kind,
                key: "label.\(category.key)",
                title: L10n.string(category.title),
                assetIds: newestFirst(members).map(\.id),
                facts: facts(for: members, topLabels: topLabels, isLessCertain: false)
            ))
        }

        for topic in ScreenshotTopic.allCases {
            let members = photos.filter { $0.screenshotTopic == topic }
            guard members.count >= minimumScreenshotPhotos else { continue }
            candidates.append(OrganizeCandidate(
                kind: .screenshots,
                key: "screenshots.\(topic.rawValue)",
                title: topic.title,
                assetIds: newestFirst(members).map(\.id),
                facts: facts(for: members, topLabels: [], isLessCertain: topic.isLessCertain)
            ))
        }

        return candidates.sorted { lhs, rhs in
            lhs.assetIds.count != rhs.assetIds.count ? lhs.assetIds.count > rhs.assetIds.count : lhs.key < rhs.key
        }
    }

    private static func newestFirst(_ members: [LabelCandidatePhoto]) -> [LabelCandidatePhoto] {
        members.sorted { ($0.createdAt, $0.id) > ($1.createdAt, $1.id) }
    }

    private static func facts(for members: [LabelCandidatePhoto], topLabels: [String], isLessCertain: Bool) -> OrganizeFacts {
        OrganizeFacts(
            firstDate: members.map(\.createdAt).min(),
            lastDate: members.map(\.createdAt).max(),
            topLabels: topLabels,
            isLessCertain: isLessCertain
        )
    }
}
