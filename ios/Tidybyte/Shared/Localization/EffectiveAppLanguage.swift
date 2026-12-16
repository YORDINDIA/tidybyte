import Foundation

extension AppLanguage {
    /// The language the UI renders in: the in-app override, else the first device
    /// language TidyByte ships, else English.
    ///
    /// Matches `LanguageStore.effectiveLanguage`, but reads the stored choice
    /// directly, so a service off the main actor can call it.
    static func effective(choice: AppLanguage? = LanguagePreferenceStore.stored(),
                          preferred: [String] = Locale.preferredLanguages) -> AppLanguage {
        if let choice, choice != .system { return choice }
        return matchingDeviceLanguage(preferred: preferred) ?? .english
    }
}
