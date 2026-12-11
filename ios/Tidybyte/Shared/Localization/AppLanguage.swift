import Foundation

/// Every language TidyByte ships UI for, plus `.system`.
///
/// `.system` is the default and means "follow the device": the app renders in
/// whatever language iOS resolves for it, which is the device language unless
/// the user picked a per-app language in iOS Settings. Every other case is an
/// explicit override chosen in TidyByte's own Settings screen.
///
/// The raw values are BCP-47 language identifiers and must match the
/// localization identifiers declared in `Localizable.xcstrings` (`hi`,
/// `pt-BR`, `zh-Hans`, …). `LanguageCoverageTests` fails when a case has no
/// translations, so adding a language here without translating it is a build
/// error rather than a silent English fallback.
///
/// This type is Foundation-only and compiled into the widget extension as well
/// as the app, so both processes resolve the same language from the same
/// stored preference.
enum AppLanguage: String, CaseIterable, Identifiable, Sendable {
    case system
    case english = "en"
    case hindi = "hi"
    case bengali = "bn"
    case tamil = "ta"
    case telugu = "te"
    case marathi = "mr"
    case gujarati = "gu"
    case kannada = "kn"
    case malayalam = "ml"
    case punjabi = "pa"
    case spanish = "es"
    case french = "fr"
    case german = "de"
    case portugueseBrazil = "pt-BR"
    case italian = "it"
    case japanese = "ja"
    case korean = "ko"
    case chineseSimplified = "zh-Hans"
    case russian = "ru"
    case arabic = "ar"
    case hebrew = "he"
    case chineseTraditional = "zh-Hant"
    case indonesian = "id"
    case vietnamese = "vi"
    case thai = "th"
    case turkish = "tr"
    case polish = "pl"
    case dutch = "nl"
    case ukrainian = "uk"
    case malay = "ms"
    case romanian = "ro"
    case czech = "cs"
    case greek = "el"
    case swedish = "sv"
    case urdu = "ur"
    case odia = "or"
    case englishAustralia = "en-AU"
    case englishCanada = "en-CA"
    case englishUnitedKingdom = "en-GB"
    case frenchCanada = "fr-CA"

    var id: String { rawValue }

    /// The concrete language code, or `nil` for `.system`.
    var code: String? { self == .system ? nil : rawValue }

    /// The languages that actually have translations. `.system` is excluded
    /// because it is a mode, not a language.
    static var concreteLanguages: [AppLanguage] {
        allCases.filter { $0 != .system }
    }

    /// The language's name in its own script.
    ///
    /// Deliberately never translated. A user hunting for their language scans
    /// for the endonym; rendering "Japanese" in Japanese-for-someone-who-reads-
    /// English helps nobody, and rendering it in the *current* UI language
    /// means a user stuck in a language they cannot read cannot find their way
    /// out. Endonyms are the one string in the app that must stay constant.
    var endonym: String {
        switch self {
        case .system: "Automatic"
        case .english: "English"
        case .hindi: "हिन्दी"
        case .bengali: "বাংলা"
        case .tamil: "தமிழ்"
        case .telugu: "తెలుగు"
        case .marathi: "मराठी"
        case .gujarati: "ગુજરાતી"
        case .kannada: "ಕನ್ನಡ"
        case .malayalam: "മലയാളം"
        case .punjabi: "ਪੰਜਾਬੀ"
        case .spanish: "Español"
        case .french: "Français"
        case .german: "Deutsch"
        case .portugueseBrazil: "Português (Brasil)"
        case .italian: "Italiano"
        case .japanese: "日本語"
        case .korean: "한국어"
        case .chineseSimplified: "简体中文"
        case .russian: "Русский"
        case .arabic: "العربية"
        case .hebrew: "עברית"
        case .chineseTraditional: "繁體中文"
        case .indonesian: "Bahasa Indonesia"
        case .vietnamese: "Tiếng Việt"
        case .thai: "ไทย"
        case .turkish: "Türkçe"
        case .polish: "Polski"
        case .dutch: "Nederlands"
        case .ukrainian: "Українська"
        case .malay: "Bahasa Melayu"
        case .romanian: "Română"
        case .czech: "Čeština"
        case .greek: "Ελληνικά"
        case .swedish: "Svenska"
        case .urdu: "اردو"
        case .odia: "ଓଡ଼ିଆ"
        case .englishAustralia: "English (Australia)"
        case .englishCanada: "English (Canada)"
        case .englishUnitedKingdom: "English (U.K.)"
        case .frenchCanada: "Français (Canada)"
        }
    }

    /// The SwiftUI text environment must keep the selected bundle's language
    /// and region for language families with several shipped variants.
    var regionalTextLocale: Locale? {
        switch self {
        case .english, .englishAustralia, .englishCanada, .englishUnitedKingdom,
             .french, .frenchCanada:
            Locale(identifier: rawValue)
        default:
            nil
        }
    }

    /// Languages written right to left. Drives the layout direction the app
    /// injects at the root; see `LanguageStore.layoutDirection`.
    var isRightToLeft: Bool {
        switch self {
        case .arabic, .hebrew, .urdu: true
        default: false
        }
    }

    /// The device's language as one of ours, or `nil` when iOS is set to a
    /// language TidyByte does not ship.
    ///
    /// Matching walks the device's full preference list, so a device set to
    /// an unsupported language followed by French lands on French. If none
    /// match, Settings can show that the device languages are unsupported.
    static func matchingDeviceLanguage(preferred: [String] = Locale.preferredLanguages) -> AppLanguage? {
        for identifier in preferred {
            if let match = match(identifier: identifier) { return match }
        }
        return nil
    }

    /// Maps a single BCP-47 identifier onto a shipped language, ignoring region
    /// and script subtags that we do not differentiate on.
    ///
    /// Supported English and French regions resolve to their own bundles.
    /// Other regional tags use the shipped base language; Portuguese resolves
    /// to Brazilian Portuguese. Chinese resolves by script, then by region.
    static func match(identifier: String) -> AppLanguage? {
        let tag = identifier.replacingOccurrences(of: "_", with: "-")
        let parts = tag.split(separator: "-").map(String.init)
        guard let base = parts.first?.lowercased() else { return nil }

        // A singleton starts an extension or private-use suffix. Its values
        // cannot select the language's script or region.
        let subtags = parts.dropFirst().prefix { $0.count > 1 }.map { $0.lowercased() }
        if base == "zh" {
            if subtags.contains("hant") { return .chineseTraditional }
            // An explicit script wins over the region, including zh-Hans-HK.
            if subtags.contains("hans") { return .chineseSimplified }
            // Regions that imply Traditional even without a script subtag.
            let traditionalRegions: Set<String> = ["tw", "hk", "mo"]
            if subtags.contains(where: { traditionalRegions.contains($0) }) { return .chineseTraditional }
            return .chineseSimplified
        }

        let region = subtags.first { $0.count == 2 && $0.utf8.allSatisfy { $0 >= 97 && $0 <= 122 } }
        switch base {
        case "en":
            switch region {
            case "au": return .englishAustralia
            case "ca": return .englishCanada
            case "gb": return .englishUnitedKingdom
            default: return .english
            }
        case "hi": return .hindi
        case "bn": return .bengali
        case "ta": return .tamil
        case "te": return .telugu
        case "mr": return .marathi
        case "gu": return .gujarati
        case "kn": return .kannada
        case "ml": return .malayalam
        case "pa": return .punjabi
        case "es": return .spanish
        case "fr": return region == "ca" ? .frenchCanada : .french
        case "de": return .german
        case "pt": return .portugueseBrazil
        case "it": return .italian
        case "ja": return .japanese
        case "ko": return .korean
        case "ru": return .russian
        case "ar": return .arabic
        case "he": return .hebrew
        case "id": return .indonesian
        case "vi": return .vietnamese
        case "th": return .thai
        case "tr": return .turkish
        case "pl": return .polish
        case "nl": return .dutch
        case "uk": return .ukrainian
        case "ms": return .malay
        case "ro": return .romanian
        case "cs": return .czech
        case "el": return .greek
        case "sv": return .swedish
        case "ur": return .urdu
        case "or": return .odia
        default: return nil
        }
    }
}
