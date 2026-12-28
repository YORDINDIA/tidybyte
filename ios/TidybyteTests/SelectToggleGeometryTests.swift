import SwiftUI
import UIKit
import XCTest
@testable import Tidybyte

/// `SelectToggleHitTests` covers real touches. These cover what a unit test can
/// see: the spoken label, the size, and that no `UIButton` is mounted.
@MainActor
final class SelectToggleGeometryTests: XCTestCase {
    func testLabelNamesTheNextActionInEveryAppLanguage() throws {
        for language in AppLanguage.concreteLanguages {
            let url = try XCTUnwrap(Bundle.main.url(forResource: language.rawValue, withExtension: "lproj"))
            let bundle = try XCTUnwrap(Bundle(url: url))
            for (key, selected) in [("Select %@", false), ("Deselect %@", true)] {
                let template = bundle.localizedString(forKey: key, value: key, table: nil)
                for name in ["photo", "IMG 50% 📷.HEIC"] {
                    // Foundation isolates a Latin filename inside an RTL label.
                    let expected = String(format: template, locale: Locale(identifier: language.rawValue), arguments: [name])
                    XCTAssertEqual(
                        SelectToggle.label(isSelected: selected, itemName: name, language: language), expected,
                        language.rawValue
                    )
                }
            }
        }
    }

    func testTargetIsAtLeast44PointsInBothLayoutsAndStates() {
        for overPhoto in [false, true] {
            for selected in [false, true] {
                let toggle = SelectToggle(isSelected: selected, itemName: "photo", overPhoto: overPhoto) {}
                let size = UIHostingController(rootView: toggle).sizeThatFits(in: CGSize(width: 300, height: 300))
                XCTAssertGreaterThanOrEqual(size.width, 44)
                XCTAssertGreaterThanOrEqual(size.height, 44)
            }
        }
    }

    /// iOS 18 crashed in `-[UIButton _baselineOffsetsAtSize:]` when it laid out
    /// this row off the main thread. No `UIButton` in the row, no such call.
    func testLargeFileRowMountsNoUIButton() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let asset = AssetSummary(
            id: "large", mediaType: .video, creationDate: .now, modificationDate: .now,
            pixelWidth: 1920, pixelHeight: 1080, duration: 30, fileSize: 100, filename: "large.mov",
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
        let list = List {
            ForEach([false, true], id: \.self) { selected in
                LargeFileRow(asset: asset, isSelected: selected, photoService: PhotoLibraryService(),
                             onToggle: {}, onPreview: {})
            }
        }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: list)
        window.isHidden = false
        defer { window.isHidden = true }

        func views<T: UIView>(_ type: T.Type, in view: UIView) -> [T] {
            (view as? T).map { [$0] } ?? view.subviews.flatMap { views(type, in: $0) }
        }
        let clock = ContinuousClock()
        let deadline = clock.now.advanced(by: .seconds(3))
        while views(UICollectionViewCell.self, in: window).count < 2 && clock.now < deadline {
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(20))
        }
        XCTAssertGreaterThanOrEqual(views(UICollectionViewCell.self, in: window).count, 2, "The rows must be mounted")
        XCTAssertTrue(views(UIButton.self, in: window).isEmpty)
    }
}
