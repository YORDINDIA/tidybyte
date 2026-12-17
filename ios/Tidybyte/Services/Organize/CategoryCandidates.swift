import Foundation

/// Turns Smart Categories results into Organize candidates for "Create Albums".
enum CategoryCandidates {
    /// One candidate per selected category that has photos, in category order.
    /// Members are newest first, with no duplicates. A photo in several
    /// selected categories appears in each.
    static func make(photos: [CategorizedPhoto], selected: Set<PhotoCategory>) -> [OrganizeCandidate] {
        PhotoCategory.allCases.compactMap { category in
            guard selected.contains(category) else { return nil }
            let members = photos
                .filter { $0.categories.contains(category) }
                .sorted { lhs, rhs in
                    let left = lhs.asset.creationDate ?? .distantPast
                    let right = rhs.asset.creationDate ?? .distantPast
                    return left != right ? left > right : lhs.asset.id < rhs.asset.id
                }
            var seen = Set<String>()
            let ids = members.map(\.asset.id).filter { seen.insert($0).inserted }
            guard !ids.isEmpty else { return nil }
            let dates = members.compactMap(\.asset.creationDate)
            return OrganizeCandidate(
                kind: .category,
                key: "smartCategory.\(category.rawValue)",
                title: category.title,
                assetIds: ids,
                facts: OrganizeFacts(firstDate: dates.min(), lastDate: dates.max())
            )
        }
    }
}
