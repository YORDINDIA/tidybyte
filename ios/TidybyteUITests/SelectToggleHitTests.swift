import XCTest

@MainActor
final class SelectToggleHitTests: XCTestCase {
    private func expectCounts(_ value: String, in counts: XCUIElement, at point: String,
                              file: StaticString = #filePath, line: UInt = #line) {
        let updated = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", value), object: counts)
        XCTAssertEqual(XCTWaiter.wait(for: [updated], timeout: 3), .completed,
                       "\(point): expected \(value), observed \(counts.label); \(counts.value as? String ?? "")", file: file, line: line)
    }

    func testSelectionWinsAtTheCenterAndFourCornersOfBothHitTargets() {
        let app = XCUIApplication()
        app.launchArguments = ["-uitest-delete-hit-target"]
        app.launch()
        for name in ["list", "grid"] {
            let noun = name == "grid" ? "photo" : "file"
            let matches = app.buttons.matching(NSPredicate(format: "label IN %@", ["Select " + noun, "Deselect " + noun]))
            let toggle = matches.element
            guard toggle.waitForExistence(timeout: 10) else { return XCTFail("Missing \(name) toggle") }
            XCTAssertEqual(matches.count, 1, "Each layout must expose exactly one selection button")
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
                for useWindow in [false, true] {
                    let frame = toggle.frame
                    let expected = CGPoint(x: frame.midX + offset.dx, y: frame.midY + offset.dy)
                    let point = useWindow ? app.coordinate(withNormalizedOffset: .zero).withOffset(
                        CGVector(dx: expected.x - app.frame.minX, dy: expected.y - app.frame.minY)
                    ) : center.withOffset(offset)
                    let actual = point.screenPoint
                    XCTAssertEqual(actual.x, expected.x, accuracy: 0.5)
                    XCTAssertEqual(actual.y, expected.y, accuracy: 0.5)
                    point.tap()
                    total += 1
                    expectCounts("\(total)/0", in: counts,
                                 at: "\(name), window=\(useWindow), frame=\(frame), expected=\(expected), tap=\(actual)")
                }
            }
            // Prove misses do reach the preview behind this control.
            center.withOffset(CGVector(dx: 55, dy: 0)).tap()
            expectCounts("\(total)/1", in: counts, at: "\(name), outside target")
        }
    }
}
