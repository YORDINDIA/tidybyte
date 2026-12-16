import Foundation

/// Accepts or rejects one model-written album title. Pure: no model, no I/O.
///
/// A rejected title keeps the template title, so the rules only need to be
/// strict. They keep a title short, plain, specific to the facts, and distinct
/// from every other album name.
enum TitleValidator {
    static let maxLength = 40

    /// UTC Gregorian. Template dates are formatted in GMT, so the years agree.
    static let utcCalendar: Calendar = {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        return calendar
    }()

    /// The trimmed title when every rule passes, otherwise nil.
    ///
    /// - Parameter taken: Titles the new title must not equal: other proposals
    ///   and existing albums. Comparison ignores case, diacritics and punctuation.
    static func accept(_ raw: String, facts: OrganizeFacts, taken: [String],
                       calendar: Calendar = TitleValidator.utcCalendar) -> String? {
        let title = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty, title.count <= maxLength else { return nil }
        guard !title.unicodeScalars.contains(where: isForbidden) else { return nil }
        // Digits only, ignoring spaces, for example "2024" or "20 24".
        guard !title.filter({ !$0.isWhitespace }).allSatisfy(\.isNumber) else { return nil }
        guard !wrapsWholeTitle(title) else { return nil }

        let key = AlbumTargetMatcher.normalizeTitle(title)
        // Rejects a title with no letter or digit, such as "..." or "—".
        guard !key.isEmpty else { return nil }
        guard !taken.contains(where: { AlbumTargetMatcher.normalizeTitle($0) == key }) else { return nil }

        // Whole-word containment: " paris " must appear in " paris 2024 ", so "Paris" does not match "Parisian".
        let words = " \(key) "
        if let place = facts.placeName.map(AlbumTargetMatcher.normalizeTitle), !place.isEmpty,
           !words.contains(" \(place) ") {
            return nil
        }
        if let year = singleYear(facts, calendar: calendar), !words.contains(" \(year) ") {
            return nil
        }
        // A model can invent a year. Every four-digit number must be a year the facts cover.
        guard yearsInTitle(title).isSubset(of: spanYears(facts, calendar: calendar)) else { return nil }
        return title
    }

    /// The year of the facts' dates when they all fall in one year, otherwise nil.
    static func singleYear(_ facts: OrganizeFacts, calendar: Calendar) -> Int? {
        let years = Set([facts.firstDate, facts.lastDate].compactMap { $0 }
            .map { calendar.component(.year, from: $0) })
        return years.count == 1 ? years.first : nil
    }

    /// Every run of exactly four ASCII digits in the title, as numbers.
    static func yearsInTitle(_ title: String) -> Set<Int> {
        Set(title.split { !($0.isASCII && $0.isNumber) }.filter { $0.count == 4 }.compactMap { Int($0) })
    }

    /// Every year from the earliest to the latest of the facts' dates. Empty when the facts have no dates.
    static func spanYears(_ facts: OrganizeFacts, calendar: Calendar) -> Set<Int> {
        let years = [facts.firstDate, facts.lastDate].compactMap { $0 }.map { calendar.component(.year, from: $0) }
        guard let first = years.min(), let last = years.max() else { return [] }
        return Set(first...last)
    }

    /// Control and line-break characters, emoji, and the joiners that build emoji sequences.
    private static func isForbidden(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .control, .lineSeparator, .paragraphSeparator:
            return true
        default:
            break
        }
        // Zero-width joiner, variation selector 16, combining enclosing keycap.
        if [0x200D, 0xFE0F, 0x20E3].contains(scalar.value) { return true }
        // ASCII digits and # * carry the Emoji property too, so non-ASCII only.
        return scalar.properties.isEmojiPresentation || (scalar.properties.isEmoji && scalar.value > 0x7F)
    }

    /// The closing mark for each opening quote or bracket that can wrap a title.
    private static let closers: [Character: Character] = [
        "\"": "\"", "'": "'", "“": "”", "‘": "’", "„": "“", "«": "»", "‹": "›",
        "(": ")", "[": "]", "{": "}", "（": "）", "【": "】", "「": "」", "『": "』",
    ]

    /// True when the first character opens a quote or bracket that closes at the last character.
    /// `"Paris" and "Rome"` does not count, because its first quote closes early.
    static func wrapsWholeTitle(_ title: String) -> Bool {
        let chars = Array(title)
        guard chars.count >= 2, let opener = chars.first, let closer = closers[opener] else { return false }
        if closer == opener {
            return chars.dropFirst().firstIndex(of: closer) == chars.count - 1
        }
        var depth = 0
        for (index, character) in chars.enumerated() {
            if character == opener {
                depth += 1
            } else if character == closer {
                depth -= 1
            }
            if depth == 0 { return index == chars.count - 1 }
        }
        return false
    }
}
