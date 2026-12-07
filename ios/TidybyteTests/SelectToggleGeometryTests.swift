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
