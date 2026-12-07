import SwiftUI
import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class SelectToggleGeometryTests: XCTestCase {
    private func button(in view: UIView) -> UIButton? {
        if let button = view as? UIButton { return button }
        for child in view.subviews {
            if let button = button(in: child) { return button }
        }
        return nil
    }

    func testMountedSelectionButtonsRelabelBothStatesInEveryAppLanguage() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let store = LanguageStore()
        let previous = store.language
        defer { store.setLanguage(previous) }
        let names = ["photo", "IMG 50% 📷.HEIC"]
        let buttons = VStack {
            ForEach(names, id: \.self) { name in
                HStack {
                    SelectToggle(isSelected: false, itemName: name) {}
                    SelectToggle(isSelected: true, itemName: name) {}
                }
            }
        }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: buttons.modifier(RootLanguageEnvironment(languageStore: store)))
        window.isHidden = false
        defer { window.isHidden = true }

        func controls(in view: UIView) -> [UIButton] {
            if let control = view as? UIButton { return [control] }
            return view.subviews.flatMap { controls(in: $0) }
        }

        // Keep the same screen mounted while the user's in-app language changes.
        for language in AppLanguage.concreteLanguages + [.english] {
            store.setLanguage(language)
            let url = try XCTUnwrap(Bundle.main.url(forResource: language.rawValue, withExtension: "lproj"))
            let bundle = try XCTUnwrap(Bundle(url: url))
            var expected: [String: Bool] = [:]
            for (key, selected) in [("Select %@", false), ("Deselect %@", true)] {
                let template = bundle.localizedString(forKey: key, value: key, table: nil)
                for name in names {
                    // Foundation isolates a Latin filename inside an RTL label.
                    let label = String(format: template, locale: Locale(identifier: language.rawValue), arguments: [name])
                    expected[label] = selected
                }
            }
            func matches() -> Bool {
                let found = controls(in: window)
                return found.count == expected.count && found.allSatisfy {
                    expected[$0.accessibilityLabel ?? ""] == $0.isSelected
                        && $0.accessibilityTraits.contains(.selected) == $0.isSelected
                } && Set(found.compactMap(\.accessibilityLabel)) == Set(expected.keys)
            }
            let clock = ContinuousClock()
            let deadline = clock.now.advanced(by: .seconds(3))
            while !matches() && clock.now < deadline {
                window.layoutIfNeeded()
                try await Task.sleep(for: .milliseconds(15))
            }
            guard matches() else {
                let actual = controls(in: window).compactMap(\.accessibilityLabel)
                return XCTFail("\(language.rawValue): expected \(expected.keys.sorted()), rendered \(actual)")
            }
        }
    }

    func testWindowRoutesTheEntireSelectionSquareToItsNativeButton() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        for grid in [false, true] {
            for selected in [false, true] {
                let content = ZStack {
                    Color.gray.contentShape(Rectangle()).onTapGesture {}
                    SelectToggle(isSelected: selected, itemName: "photo", overPhoto: grid) {}
                }.frame(width: 160, height: 76)
                let window = UIWindow(windowScene: scene)
                window.rootViewController = UIHostingController(rootView: content)
                window.isHidden = false
                defer { window.isHidden = true }
                let clock = ContinuousClock()
                let deadline = clock.now.advanced(by: .seconds(3))
                while (button(in: window)?.bounds.width ?? 0) < 44 && clock.now < deadline {
                    window.layoutIfNeeded()
                    try await Task.sleep(for: .milliseconds(20))
                }
                let control = try XCTUnwrap(button(in: window))
                let bounds = control.bounds
                let frame = control.convert(bounds, to: window)
                XCTAssertGreaterThanOrEqual(bounds.width, 44)
                XCTAssertGreaterThanOrEqual(bounds.height, 44)
                for dx in stride(from: -21, through: 21, by: 3) {
                    for dy in stride(from: -21, through: 21, by: 3) {
                        let local = CGPoint(x: bounds.midX + CGFloat(dx), y: bounds.midY + CGFloat(dy))
                        let point = control.convert(local, to: window)
                        let hit = window.hitTest(point, with: nil)
                        let message = "grid=\(grid) selected=\(selected) bounds=\(bounds) frame=\(frame) point=\(point) hit=\(String(describing: hit))"
                        XCTAssertTrue(control.point(inside: local, with: nil), message)
                        guard hit === control || hit?.isDescendant(of: control) == true else {
                            return XCTFail(message)
                        }
                    }
                }
            }
        }
    }
}
