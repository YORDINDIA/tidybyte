import XCTest

@MainActor
final class SelectToggleHitTests: XCTestCase {
    func testSelectionWinsAtTheCenterAndFourCornersOfBothHitTargets() {
        let app = XCUIApplication()
        app.launchArguments = ["-uitest-delete-hit-target"]
        app.launch()
        for name in ["list", "grid"] {
            let toggle = app.buttons["select-\(name)"]
            guard toggle.waitForExistence(timeout: 10) else { return XCTFail("Missing \(name) toggle") }
            XCTAssertGreaterThanOrEqual(toggle.frame.width, 44)
            XCTAssertGreaterThanOrEqual(toggle.frame.height, 44)
            let counts = app.staticTexts["counts-\(name)"]
            let center = toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
            let offsets = [CGVector.zero] + [-20, 20].flatMap { x in
                [-20, 20].map { y in CGVector(dx: CGFloat(x), dy: CGFloat(y)) }
            }
            var total = 0
            for offset in offsets {
                // Tap the same point in both selection states.
                for _ in 0..<2 {
                    center.withOffset(offset).tap()
                    total += 1
                    XCTAssertEqual(counts.label, "\(total)/0", "\(name), offset \(offset)")
                }
            }
            // Prove misses do reach the preview behind this control.
            center.withOffset(CGVector(dx: 55, dy: 0)).tap()
            XCTAssertEqual(counts.label, "\(total)/1")
        }
    }
}
