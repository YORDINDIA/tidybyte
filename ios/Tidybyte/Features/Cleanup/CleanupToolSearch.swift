import Foundation

enum CleanupToolSearch {
    struct Match: Identifiable, Sendable {
        let tool: CleanupTool
        /// The visible section copy that explained an otherwise obscure hit.
        let context: String?
        var id: CleanupTool { tool }
    }

    /// nil keeps the normal grouped home. An empty array is an active search
    /// with no results. This only searches the tool catalog, never the library.
    static func results(for query: String, locale: Locale) -> [Match]? {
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
        var names: [Match] = []
        var descriptions: [Match] = []
        var categories: [Match] = []
        for category in CleanupToolCategory.allCases {
            let title = category.title
            let subtitle = category.subtitle
            for tool in category.tools {
                let name = tool.name
                let details = name + " " + tool.description
                if matches(name) {
                    names.append(Match(tool: tool, context: nil))
                } else if matches(details) {
                    descriptions.append(Match(tool: tool, context: nil))
                } else if matches(details + " " + title) {
                    categories.append(Match(tool: tool, context: title))
                } else if matches(details + " " + subtitle) {
                    categories.append(Match(tool: tool, context: subtitle))
                } else if matches(details + " " + title + " " + subtitle) {
                    categories.append(Match(tool: tool, context: title + " · " + subtitle))
                }
            }
        }
        return names + descriptions + categories
    }
}
