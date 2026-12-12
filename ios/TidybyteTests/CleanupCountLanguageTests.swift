import XCTest
@testable import Tidybyte

@MainActor
final class CleanupCountLanguageTests: XCTestCase {
    func testBatchCountsAppearInTheGrammaticalOrderOfEachLanguage() throws {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        let totalFirst: Set<AppLanguage> = [.bengali, .gujarati, .hindi, .japanese, .kannada, .korean,
                                            .malayalam, .marathi, .punjabi, .tamil, .telugu]
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            for (completed, failed) in [(0, 3), (2, 5), (8, 1), (12, 4)] {
                let total = completed + failed
                let expected = totalFirst.contains(language) ? [total, completed, failed] : [completed, total, failed]
                let compressed = try XCTUnwrap(CompressionBatchRunner.failureSummary(completed: completed, failed: failed))
                let live = LivePhotosConverterViewModel()
                let commitFailures = failed / 2
                live.finishBatch((committed: completed, failed: commitFailures),
                                 conversionFailures: failed - commitFailures, selectedCount: total)
                let converted = try XCTUnwrap(live.errorMessage)
                for text in [compressed, converted] {
                    let numbers = text.split { !$0.isNumber }.map { digits in
                        digits.reduce(0) { $0 * 10 + ($1.wholeNumberValue ?? 0) }
                    }
                    XCTAssertEqual(numbers, expected, "\(language.rawValue): \(text)")
                }
                if !language.isEnglishLocalization {
                    XCTAssertNotEqual(compressed, "Compressed \(completed) of \(total). \(failed) failed.")
                    XCTAssertNotEqual(converted, "Converted \(completed) of \(total). \(failed) failed.")
                }
            }
        }
    }

    func testScanScaffoldsShowTheChosenLanguageAndItsPluralForm() {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        let blurry = BlurryPhotosView()
        let categories = SmartCategoriesView()
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            for count in [0, 1, 2, 3, 5, 11, 21, 42] {
                let issues = blurry.scanningView(progress: 0.5, issueCount: count).detail
                let photos = categories.scanningView(progress: 0.5, photoCount: count).detail
                XCTAssertEqual(issues, L10n.format("%lld issues found", language: language, count))
                XCTAssertEqual(photos, L10n.format("%lld photos", language: language, count))
                if [.german, .japanese, .russian].contains(language) {
                    XCTAssertNotEqual(issues, L10n.format("%lld issues found", language: .english, count))
                    XCTAssertNotEqual(photos, L10n.format("%lld photos", language: .english, count))
                }
            }
        }
    }
}
