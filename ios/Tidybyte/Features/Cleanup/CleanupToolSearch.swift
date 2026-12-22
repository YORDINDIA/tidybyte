import Foundation

enum CleanupToolSearch {
    /// nil keeps the normal grouped home. An empty array is an active search
    /// with no results. This only searches the tool catalog, never the library.
    static func results(for query: String, locale: Locale) -> [CleanupTool]? {
        let terms = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        guard !terms.isEmpty else { return nil }

        func matches(_ text: String) -> Bool {
            terms.allSatisfy {
                text.range(of: $0, options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive],
                           locale: locale) != nil
            }
        }

        // Prioritize direct name matches, then descriptions, then broad
        // category matches. Preserve browsing order within each tier.
        var names: [CleanupTool] = []
        var descriptions: [CleanupTool] = []
        var categories: [CleanupTool] = []
        for category in CleanupToolCategory.allCases {
            let title = category.title
            for tool in category.tools {
                let name = tool.name
                let details = name + " " + tool.description
                if matches(name) {
                    names.append(tool)
                } else if matches(details) {
                    descriptions.append(tool)
                } else if matches(details + " " + title) {
                    categories.append(tool)
                }
            }
        }
        return names + descriptions + categories
    }
}
