import XCTest
@testable import Tidybyte

/// Pins the language-resolution rules, which decide what a fresh install shows
/// before the user touches anything.
final class AppLanguageTests: XCTestCase {

    // MARK: - Device matching

    func testExactCodeMatches() {
        XCTAssertEqual(AppLanguage.match(identifier: "hi"), .hindi)
        XCTAssertEqual(AppLanguage.match(identifier: "de"), .german)
        XCTAssertEqual(AppLanguage.match(identifier: "ja"), .japanese)
    }

    func testSupportedRegionalBundlesAndBaseFallbacks() {
        // A device set to German-in-Austria must get German, not the fallback.
        XCTAssertEqual(AppLanguage.match(identifier: "de-AT"), .german)
        XCTAssertEqual(AppLanguage.match(identifier: "fr-CA"), .frenchCanada)
        XCTAssertEqual(AppLanguage.match(identifier: "en-GB"), .englishUnitedKingdom)
        // Underscore form is what `Locale.preferredLanguages` sometimes yields.
        XCTAssertEqual(AppLanguage.match(identifier: "en_US"), .english)
    }

    func testPortugueseVariantsAllResolveToTheShippedVariant() {
        // Preserve the existing unqualified Portuguese fallback.
        XCTAssertEqual(AppLanguage.match(identifier: "pt"), .portugueseBrazil)
        XCTAssertEqual(AppLanguage.match(identifier: "pt-PT"), .portugueseBrazil)
        XCTAssertEqual(AppLanguage.match(identifier: "pt-BR"), .portugueseBrazil)
    }

    func testChineseScriptDecidesTheVariant() {
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hans"), .chineseSimplified)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-CN"), .chineseSimplified)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-SG"), .chineseSimplified)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hant"), .chineseTraditional)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-TW"), .chineseTraditional)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-HK"), .chineseTraditional)
    }

    func testChineseLanguagePreferenceUsesOnlyTheLanguageScriptAndRegion() {
        for script in ["", "Hans", "Hant"] {
            for region in ["", "CN", "SG", "HK", "TW", "MO"] {
                let traditional = script == "Hant" || (script.isEmpty && ["HK", "TW", "MO"].contains(region))
                let expected: AppLanguage = traditional ? .chineseTraditional : .chineseSimplified
                for suffix in [[], ["x", "hans"], ["x", "hant"], ["u", "rg", "twzzzz", "x", "hans"]] {
                    let core = ["zh", script, region].filter { !$0.isEmpty }
                    for separator in ["-", "_"] {
                        let tag = (core + suffix).joined(separator: separator)
                        for spelling in [tag, tag.uppercased()] {
                            XCTAssertEqual(AppLanguage.match(identifier: spelling), expected, spelling)
                            XCTAssertEqual(AppLanguage.matchingDeviceLanguage(preferred: [spelling, "fr"]), expected, spelling)
                        }
                    }
                }
            }
        }
    }

    func testExplicitSimplifiedScriptOutranksATraditionalRegion() {
        // These regions imply Traditional on their own. An explicit script
        // names the intended localization and must override that default.
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hans-HK"), .chineseSimplified)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hans-TW"), .chineseSimplified)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hans-MO"), .chineseSimplified)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hant-CN"), .chineseTraditional)
        XCTAssertEqual(AppLanguage.match(identifier: "zh-Hant-SG"), .chineseTraditional)
        XCTAssertEqual(AppLanguage.match(identifier: "zh_Hant_TW"), .chineseTraditional)
    }

    func testRegionalMatchingIgnoresExtensionsAndKeepsBaseFallbacks() {
        XCTAssertEqual(AppLanguage.match(identifier: "en_Latn_AU"), .englishAustralia)
        XCTAssertEqual(AppLanguage.match(identifier: "EN-ca-u-ca-gregory"), .englishCanada)
        XCTAssertEqual(AppLanguage.match(identifier: "en-GB-x-au"), .englishUnitedKingdom)
        XCTAssertEqual(AppLanguage.match(identifier: "en-x-ca"), .english)
        XCTAssertEqual(AppLanguage.match(identifier: "fr-BE"), .french)
        XCTAssertEqual(AppLanguage.match(identifier: "fr-x-ca"), .french)
        XCTAssertEqual(AppLanguage.match(identifier: "pt-BR-x-pt"), .portugueseBrazil)
    }

    func testTextLocaleMaintainsTheSelectedRegionalSpelling() {
        XCTAssertEqual(AppLanguage.englishUnitedKingdom.regionalTextLocale?.region?.identifier, "GB")
        XCTAssertEqual(AppLanguage.englishAustralia.regionalTextLocale?.region?.identifier, "AU")
        XCTAssertEqual(AppLanguage.frenchCanada.regionalTextLocale?.region?.identifier, "CA")
        XCTAssertNil(AppLanguage.english.regionalTextLocale?.region)
        XCTAssertNil(AppLanguage.french.regionalTextLocale?.region)
        XCTAssertNil(AppLanguage.german.regionalTextLocale)
    }

    func testUnshippedLanguageDoesNotMatch() {
        XCTAssertNil(AppLanguage.match(identifier: "ka"))
        XCTAssertNil(AppLanguage.match(identifier: "kl"))
        XCTAssertNil(AppLanguage.match(identifier: ""))
    }

    func testDeviceLanguageWalksThePreferenceList() {
        // The first supported preference wins; an unrecognized preference
        // never buries a later supported localization.
        XCTAssertEqual(
            AppLanguage.matchingDeviceLanguage(preferred: ["pt-PT", "en-GB"]),
            .portugueseBrazil
        )
        XCTAssertEqual(
            AppLanguage.matchingDeviceLanguage(preferred: ["ka", "fr"]),
            .french
        )
        XCTAssertNil(AppLanguage.matchingDeviceLanguage(preferred: ["ka", "kl"]))
    }

    // MARK: - Shape

    func testEveryLanguageExceptSystemHasTranslations() {
        // `system` is a mode, not a language, so it must not appear in the
        // picker. That a case really ships translations is asserted in
        // `LanguageCoverageTests`; this only pins the shape of the list.
        XCTAssertFalse(AppLanguage.concreteLanguages.contains(.system))
        XCTAssertEqual(AppLanguage.concreteLanguages.count, AppLanguage.allCases.count - 1)
    }

    func testRightToLeftLanguagesAreMarked() {
        XCTAssertTrue(AppLanguage.arabic.isRightToLeft)
        XCTAssertTrue(AppLanguage.hebrew.isRightToLeft)
        XCTAssertTrue(AppLanguage.urdu.isRightToLeft)
        let rtl: Set<AppLanguage> = [.arabic, .hebrew, .urdu]
        for language in AppLanguage.concreteLanguages where !rtl.contains(language) {
            XCTAssertFalse(language.isRightToLeft, "\(language.rawValue) must not be right-to-left")
        }
    }

    func testEndonymsAreNotTranslated() {
        // The picker must be usable by someone who cannot read the current UI
        // language, so each endonym has to stay in its own script regardless of
        // the active language.
        XCTAssertEqual(AppLanguage.japanese.endonym, "日本語")
        XCTAssertEqual(AppLanguage.arabic.endonym, "العربية")
        XCTAssertEqual(AppLanguage.hindi.endonym, "हिन्दी")
        XCTAssertEqual(AppLanguage.english.endonym, "English")
    }

    func testEveryShippedLanguageMatchesItsCodeAndSurvivesExtensionSubtags() {
        for language in AppLanguage.concreteLanguages {
            XCTAssertEqual(AppLanguage.match(identifier: language.rawValue), language, language.rawValue)
            XCTAssertEqual(AppLanguage.match(identifier: language.rawValue + "-x-test"), language, language.rawValue)
        }
        XCTAssertEqual(AppLanguage.match(identifier: "ur-PK"), .urdu)
        XCTAssertEqual(AppLanguage.match(identifier: "or-IN"), .odia)
        XCTAssertEqual(AppLanguage.match(identifier: "es-MX"), .spanish)
    }

    func testCodeIsNilOnlyForSystem() {
        XCTAssertNil(AppLanguage.system.code)
        for language in AppLanguage.concreteLanguages {
            XCTAssertEqual(language.code, language.rawValue)
        }
    }
}

/// The stored preference: absent means "follow the device", and a value we no
/// longer recognize must not brick the UI.
final class LanguagePreferenceStoreTests: XCTestCase {
    private var suite: UserDefaults!
    private var suiteName: String!

    override func setUp() {
        super.setUp()
        suiteName = "LanguagePreferenceStoreTests.\(UUID().uuidString)"
        suite = UserDefaults(suiteName: suiteName)
    }

    override func tearDown() {
        clearLanguageOverride()
        super.tearDown()
    }

    private func clearLanguageOverride() {
        suite.removePersistentDomain(forName: suiteName)
        // A save to a scratch suite mirrors into standard defaults. The app and
        // widget can also have an override in their shared App Group suite.
        LanguagePreferenceStore.save(nil)
    }

    func testFixtureCleanupRemovesEveryLanguageFromScratchStandardAndSharedDefaults() {
        let stores = [suite!, UserDefaults.standard, AppGroupStore.defaults]
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            LanguagePreferenceStore.save(language, to: suite)
            for store in stores {
                XCTAssertEqual(store.string(forKey: LanguagePreferenceStore.key), language.rawValue)
            }
            clearLanguageOverride()
            for store in stores {
                XCTAssertNil(store.string(forKey: LanguagePreferenceStore.key), language.rawValue)
            }
        }
    }

    func testAbsentMeansNoOverride() {
        XCTAssertNil(LanguagePreferenceStore.stored(in: suite))
    }

    func testSavedLanguageRoundTrips() {
        LanguagePreferenceStore.save(.german, to: suite)
        XCTAssertEqual(LanguagePreferenceStore.stored(in: suite), .german)
    }

    func testSavingSystemClearsTheOverride() {
        LanguagePreferenceStore.save(.german, to: suite)
        LanguagePreferenceStore.save(.system, to: suite)
        // "Automatic" and a fresh install must behave identically, so the key
        // is removed rather than stored as "system".
        XCTAssertNil(suite.string(forKey: LanguagePreferenceStore.key))
        XCTAssertNil(LanguagePreferenceStore.stored(in: suite))
    }

    func testUnrecognizedStoredValueFallsBackToNoOverride() {
        // A language removed in a later version, or a hand-edited preference.
        suite.set("kl-GL", forKey: LanguagePreferenceStore.key)
        XCTAssertNil(LanguagePreferenceStore.stored(in: suite))
    }

    func testStoredSystemStringIsTreatedAsNoOverride() {
        suite.set(AppLanguage.system.rawValue, forKey: LanguagePreferenceStore.key)
        XCTAssertNil(LanguagePreferenceStore.stored(in: suite))
    }
}

/// The appearance picker, whose default must remain "follow the device".
final class AppearancePreferenceTests: XCTestCase {
    private var suite: UserDefaults!
    private var suiteName: String!

    override func setUp() {
        super.setUp()
        suiteName = "AppearancePreferenceTests.\(UUID().uuidString)"
        suite = UserDefaults(suiteName: suiteName)
    }

    override func tearDown() {
        suite.removePersistentDomain(forName: suiteName)
        super.tearDown()
    }

    func testDefaultFollowsTheDevice() {
        XCTAssertEqual(AppearancePreferenceStore.stored(in: suite), .system)
        XCTAssertNil(AppAppearance.system.colorScheme, "system must leave the scheme unset so iOS stays in charge")
    }

    func testOverrideRoundTrips() {
        AppearancePreferenceStore.save(.dark, to: suite)
        XCTAssertEqual(AppearancePreferenceStore.stored(in: suite), .dark)
        XCTAssertEqual(AppAppearance.dark.colorScheme, .dark)
    }

    func testSavingSystemClearsTheOverride() {
        AppearancePreferenceStore.save(.dark, to: suite)
        AppearancePreferenceStore.save(.system, to: suite)
        XCTAssertNil(suite.string(forKey: AppearancePreferenceStore.key))
    }

    func testUnrecognizedValueFallsBackToSystem() {
        suite.set("sepia", forKey: AppearancePreferenceStore.key)
        XCTAssertEqual(AppearancePreferenceStore.stored(in: suite), .system)
    }
}

/// Haptics default to on, because that is what every build before the setting
/// did. An absent key must not read as "off".
final class HapticsPreferenceTests: XCTestCase {
    private var suite: UserDefaults!
    private var suiteName: String!

    override func setUp() {
        super.setUp()
        suiteName = "HapticsPreferenceTests.\(UUID().uuidString)"
        suite = UserDefaults(suiteName: suiteName)
    }

    override func tearDown() {
        suite.removePersistentDomain(forName: suiteName)
        super.tearDown()
    }

    func testAbsentKeyMeansEnabled() {
        XCTAssertTrue(AppPreferences.hapticsEnabled(in: suite))
    }

    func testExplicitFalseIsHonored() {
        // `bool(forKey:)` cannot tell absent from an explicit false, which is
        // why the implementation reads `object(forKey:)`.
        AppPreferences.saveHapticsEnabled(false, in: suite)
        XCTAssertFalse(AppPreferences.hapticsEnabled(in: suite))
    }

    func testExplicitTrueIsHonored() {
        AppPreferences.saveHapticsEnabled(true, in: suite)
        XCTAssertTrue(AppPreferences.hapticsEnabled(in: suite))
    }
}
