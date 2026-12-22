import XCTest
@testable import Tidybyte

@MainActor
final class CleanupToolSearchTests: XCTestCase {
    private func search(_ query: String) -> [CleanupTool]? {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        LanguagePreferenceStore.save(.english)
        return CleanupToolSearch.results(for: query, locale: L10n.formattingLocale(for: .english))
    }

    func testEmptyQueryRestoresBrowseWhileUnmatchedQueryShowsRecovery() {
        XCTAssertNil(search(""))
        XCTAssertNil(search("  \n\t  "))
        XCTAssertEqual(search("xyzzy-no-such-tool"), [])
    }

    func testMatchesAllWordsAcrossNameAndDescriptionInAnyOrder() {
        XCTAssertEqual(search("  RÉCEIPTS   text\n"), [.textPhotos])
        XCTAssertEqual(search("receipts blurry"), [])
        XCTAssertEqual(search("ＶＩＤＥＯ compress"), [.videoCompression])
    }

    func testNamesPrecedeDescriptionsAndEachResultAppearsJustOnce() {
        // Screen Recordings appears earlier in the grid, but matches "video"
        // only in its explanation. Video Compression matches both fields.
        XCTAssertEqual(search("video"), [.videoCompression, .screenRecordings])
        XCTAssertEqual(search("compression"), [.videoCompression, .photoCompression])
    }

    func testSearchingForAnIntentFindsItsEntireSection() {
        XCTAssertEqual(search("without deleting"), CleanupToolCategory.shrink.tools)
    }

    func testEveryLocalizedNameFindsItsToolAfterSwitchingLanguage() {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            let locale = L10n.formattingLocale(for: language)
            for tool in CleanupTool.allCases {
                let name = L10n.string(tool.nameKey, language: language)
                let results = CleanupToolSearch.results(for: name, locale: locale)
                XCTAssertTrue(results?.contains(tool) == true,
                              "Missing \(tool) for \(language): \(name)")
            }
        }
    }
}
