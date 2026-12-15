import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class SettingsAndBannerPropertyTests: XCTestCase {
    func testAboutLinksToPublicRepositoryRoot() {
        XCTAssertEqual(SettingsView.repositoryURL.absoluteString, "https://github.com/YORDINDIA/tidybyte")
    }

    func testAboutRepositoryLinkFitsDuoAndIPadRows() {
        let frames = [CGSize(width: 466, height: 678), CGSize(width: 669, height: 951),
                      CGSize(width: 744, height: 1024), CGSize(width: 1024, height: 744)]
        for frame in frames {
            for language in ["en", "de", "ar"] {
                // Measure the complete label, including the icon, without allowing truncation.
                let row = SettingsView.repositoryLink
                    .fixedSize()
                    .dynamicTypeSize(.large)
                    .environment(\.locale, Locale(identifier: language))
                    .environment(\.layoutDirection, language == "ar" ? .rightToLeft : .leftToRight)
                    .environment(\.horizontalSizeClass, frame.width < 600 ? .compact : .regular)
                let host = UIHostingController(rootView: row)
                host.view.frame = CGRect(origin: .zero, size: frame)
                let size = host.sizeThatFits(in: frame)
                let context = "\(language) at \(frame)"
                XCTAssertGreaterThan(size.width, 0, context)
                XCTAssertGreaterThan(size.height, 0, context)
                // Reserve 40 points on each side for the grouped form and row insets.
                XCTAssertLessThanOrEqual(size.width, frame.width - 80, context)
                XCTAssertLessThanOrEqual(size.height, 44, context)
            }
        }
    }

    func testReminderPickerAndSchedulerAgreeAcrossStoredDaysAndCalendarChanges() throws {
        let suite = "ReminderWeekdayTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let key = AppPreferences.Key.reminderWeekday
        let priorValues: [Int?] = [nil, -1, 0, 1, 2, 3, 4, 5, 6, 7, 8]
        for first in 1...7 {
            for prior in priorValues {
                if let prior { defaults.set(prior, forKey: key) } else { defaults.removeObject(forKey: key) }
                let expected = prior.flatMap { (1...7).contains($0) ? $0 : nil } ?? first
                XCTAssertEqual(AppPreferences.reminderWeekday(in: defaults, firstWeekday: first), expected)
                AppPreferences.prepareReminderWeekday(in: defaults, firstWeekday: first)
                XCTAssertEqual(defaults.persistentDomain(forName: suite)?[key] as? Int, expected)
                for nextFirst in 1...7 {
                    AppPreferences.prepareReminderWeekday(in: defaults, firstWeekday: nextFirst)
                    XCTAssertEqual(AppPreferences.reminderWeekday(in: defaults, firstWeekday: nextFirst), expected)
                }
            }
        }
    }

    func testPhotoCompressionFooterExplainsKeepingBothOnlyWhenSelected() {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            let note = L10n.string("Off: keep both versions.", language: language)
            for description in [""] + PhotoCompressionPreset.presets.map(\.description) {
                XCTAssertEqual(SettingsView.photoCompressionFooter(description: description, deleteOriginals: true),
                               description.isEmpty ? nil : description)
                XCTAssertEqual(SettingsView.photoCompressionFooter(description: description, deleteOriginals: false),
                               description.isEmpty ? note : "\(description) \(note)")
            }
        }
    }

    func testBlurryBannerPreservesRuntimeTextAndCatalogKeyRendering() {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        let fragments = ["*_photo_*", "[album](https://example.invalid)", "`file_name`", "写真🌙\nنص"]
        for language in AppLanguage.concreteLanguages {
            LanguagePreferenceStore.save(language)
            for first in fragments {
                for second in fragments {
                    let message = first + " / " + second
                    let banner = BlurryPhotosView.errorBanner(message) {}
                    XCTAssertEqual(banner.title.text, Text(verbatim: CleanupTool.blurry.name))
                    XCTAssertEqual(banner.message.text, Text(verbatim: message))
                }
            }
        }

        let keys: [LocalizedStringKey] = ["Not Enough Space", "Something went wrong"]
        for title in keys {
            for message in keys {
                let banner = ToolErrorBanner(message: message, title: title)
                XCTAssertEqual(banner.title.text, Text(title))
                XCTAssertEqual(banner.message.text, Text(message))
            }
        }
    }
}
