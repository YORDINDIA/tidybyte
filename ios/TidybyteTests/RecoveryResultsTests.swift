import PDFKit
import Photos
import SwiftUI
import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class RecoveryResultsTests: XCTestCase {
    /// Read the actual SwiftUI text, including the button label, from a vector
    /// rendering. Only the results are drawn; the screens' library tasks never run.
    private func renderedText(_ view: AnyView, permission: PhotoPermissionState, width: CGFloat) throws -> String {
        let suite = "RecoveryResultsTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let page = view
            .defaultAppStorage(defaults)
            .environment(PhotoPermissionHandler(initialState: permission))
            .environment(\.locale, Locale(identifier: "en"))
            .frame(width: width, height: 900)
        let renderer = ImageRenderer(content: page)
        var pdf = Data()
        renderer.render { size, draw in
            pdf = UIGraphicsPDFRenderer(bounds: CGRect(origin: .zero, size: size)).pdfData { context in
                context.beginPage()
                draw(context.cgContext)
            }
        }
        let text = try XCTUnwrap(PDFDocument(data: pdf)?.string)
        return text.split(whereSeparator: \.isWhitespace).joined(separator: " ")
    }

    func testEveryCompletedEmptyResultKeepsTheLimitedPhotoRecoveryAction() throws {
        let photo = PhotoCompressionView()
        let screen = ScreenshotCleanerView()
        let smart = SmartCategoriesView()
        let pages = [
            ("No Photos", AnyView(photo.results(isLoading: false, isEmpty: true, filterHidesPhotos: false))),
            ("No Large Photos", AnyView(photo.results(isLoading: false, isEmpty: true, filterHidesPhotos: true))),
            ("No Screenshots", AnyView(screen.results(isLoading: false, isEmpty: true))),
            ("Nothing to Sort", AnyView(smart.results(areCategoriesEmpty: true, savedDate: nil)))
        ]
        for (heading, page) in pages {
            for width: CGFloat in [375, 669] {
                for status: PhotoPermissionState in [.limited, .authorized] {
                    let text = try renderedText(page, permission: status, width: width)
                    XCTAssertTrue(text.contains(heading), text)
                    XCTAssertEqual(text.contains("Add More Photos"), status == .limited, text)
                }
            }
        }
    }

    func testScanAgainClearsTheVisibleDraftBeforeStarting() {
        for initial in ["", "dog", "  faces  ", "कुत्ता", "📷 2024"] {
            var value = initial
            let draft = Binding(get: { value }, set: { value = $0 })
            var startedWith: [String] = []
            SmartCategoriesView.scanAgain(draft: draft) { startedWith.append(value) }
            XCTAssertEqual(startedWith, [""])
            XCTAssertEqual(value, "")
        }
    }

    func testSwipeGuideReflectsExistingAccessInsteadOfPromisingAnotherPrompt() {
        for state in [PhotoPermissionState.authorized, .limited, .denied, .restricted] {
            let page = OnboardingView.accessPage(for: state)
            XCTAssertEqual(page.title, state.presentation.title)
            XCTAssertEqual(page.message, state.presentation.message)
            XCTAssertNotEqual(state.presentation.action, .requestPermission)
        }
        XCTAssertEqual(OnboardingView.accessPage(for: .notDetermined).title, L10n.string("Access to Your Photos"))
    }

    func testSwipeGuidePublishesTheAnsweredPermissionAndItsSettingsLabel() async {
        let states: [(PHAuthorizationStatus, String)] = [(.notDetermined, "Not Asked Yet"), (.limited, "Limited Access"),
                                                         (.authorized, "Full Access"), (.denied, "Denied"), (.restricted, "Restricted")]
        for (prior, _) in states {
            for (answer, label) in states {
                var systemState = prior
                var displayed = prior
                var reads = 0
                let status = Binding(get: { displayed }, set: { displayed = $0 })
                await SettingsView.requestGuideAccess(request: {
                    await Task.yield()
                    XCTAssertEqual(displayed, prior)
                    systemState = answer
                }, readStatus: {
                    reads += 1
                    return systemState
                }, status: status)
                XCTAssertEqual(reads, 1)
                XCTAssertEqual(displayed, answer)
                XCTAssertEqual(SettingsView.photoPermissionLabel(for: displayed), L10n.string(label))
            }
        }
    }
}
