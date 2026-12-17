import Foundation

/// The topic of a screenshot, from its OCR tokens. English keywords only.
/// Other languages match on symbols and currency alone.
enum ScreenshotTopic: String, CaseIterable, Sendable {
    case code
    case shopping

    /// A shopping match rests on a few words, so its album is marked less certain.
    var isLessCertain: Bool { self == .shopping }

    var title: String {
        switch self {
        case .code: L10n.string("Code Screenshots")
        case .shopping: L10n.string("Shopping Screenshots")
        }
    }

    /// Code needs at least this many markers and this share of code symbols.
    /// Symbols stop chat prose with "let" or "return" from matching.
    static let codeMinimumMarkers = 3
    static let codeMinimumSymbolDensity = 0.03
    static let codeKeywords: Set<String> = ["func", "def", "import", "const", "return", "let", "var"]
    static let codeMarkers = ["{", "}", "();", "=>"]
    static let codeSymbols: Set<Character> = ["{", "}", "(", ")", "[", "]", ";", "=", "<", ">"]

    static let shoppingPhrases = [
        "add to cart", "add to bag", "buy now", "checkout", "free shipping", "subtotal", "in stock", "wishlist", "order",
    ]
    static let currencySymbols: [Character] = ["$", "€", "£", "¥", "₹"]
    static let currencyCap = 2
    static let shoppingMinimumHits = 2

    /// The topic of the joined OCR text, or nil. Code is checked first.
    static func classify(_ tokens: [String]) -> ScreenshotTopic? {
        let text = tokens.map { $0.lowercased() }.joined(separator: " ")
        if isCode(text) { return .code }
        if isShopping(text) { return .shopping }
        return nil
    }

    // MARK: - Matching

    private static func isCode(_ text: String) -> Bool {
        let keywordHits = words(in: text).filter { codeKeywords.contains(String($0)) }.count
        let markerHits = codeMarkers.reduce(0) { $0 + occurrences(of: $1, in: text) }
        guard keywordHits + markerHits >= codeMinimumMarkers else { return false }
        let visible = text.filter { !$0.isWhitespace }
        guard !visible.isEmpty else { return false }
        let symbols = visible.filter { codeSymbols.contains($0) }.count
        return Double(symbols) / Double(visible.count) >= codeMinimumSymbolDensity
    }

    private static func isShopping(_ text: String) -> Bool {
        let padded = padded(text)
        let phraseHits = shoppingPhrases.filter { padded.contains(" \($0) ") }.count
        let currencyHits = min(currencyCap, currencySymbols.filter { text.contains($0) }.count)
        return phraseHits + currencyHits >= shoppingMinimumHits
    }

    /// Letter, digit and underscore runs. Whole-word matching keeps "border" from matching "order".
    private static func words(in text: String) -> [Substring] {
        text.split { !($0.isLetter || $0.isNumber || $0 == "_") }
    }

    /// The words joined by one space, with a space at each end, so a phrase matches whole words only.
    private static func padded(_ text: String) -> String {
        " " + words(in: text).joined(separator: " ") + " "
    }

    private static func occurrences(of marker: String, in text: String) -> Int {
        text.components(separatedBy: marker).count - 1
    }
}
