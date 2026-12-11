import XCTest

@MainActor
final class SwipeKeyboardUITests: XCTestCase {
    private func wait(_ format: String, value: String? = nil, on element: XCUIElement, timeout: TimeInterval) -> Bool {
        let predicate = value.map { NSPredicate(format: format, $0) } ?? NSPredicate(format: format)
        let changed = XCTNSPredicateExpectation(predicate: predicate, object: element)
        return XCTWaiter.wait(for: [changed], timeout: timeout) == .completed
    }

    func testHardwareArrowKeysKeepAndMarkInBothLayouts() throws {
        #if !targetEnvironment(simulator)
        throw XCTSkip("The keyboard test creates fixtures only in the simulator.")
        #else
        continueAfterFailure = false
        for rtl in [false, true] {
            let app = XCUIApplication()
            if !rtl { app.resetAuthorizationStatus(for: .photos) }
            app.launchArguments = ["-uitest-reset-onboarding", "-uitest-photo-review", rtl ? "rtl" : "ltr"]
                + DynamicTypeUITests.englishLaunchArguments
            app.launch()
            let prepare = app.buttons["prepare-photo-review"]
            XCTAssertTrue(prepare.waitForExistence(timeout: 30))
            prepare.tap()
            let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
            let allow = springboard.alerts.buttons.matching(NSPredicate(
                format: "label CONTAINS[c] 'Allow' AND (label CONTAINS[c] 'Full' OR label CONTAINS[c] 'All Photos')"
            )).firstMatch
            if allow.waitForExistence(timeout: 6) { allow.tap() }

            let result = app.staticTexts["keyboard-result"]
            XCTAssertTrue(result.waitForExistence(timeout: 60), app.debugDescription)
            XCTAssertEqual(result.label, "Kept 0, marked 0")
            let delete = app.buttons["Delete"].firstMatch
            XCTAssertTrue(wait("enabled == TRUE", on: delete, timeout: 10), app.debugDescription)
            let name = rtl ? "RTL swipe deck" : "LTR swipe deck"
            let screenshot = XCTAttachment(screenshot: app.screenshot())
            screenshot.name = name
            screenshot.lifetime = .keepAlways
            add(screenshot)

            result.tap()
            app.typeKey(rtl ? .leftArrow : .rightArrow, modifierFlags: [])
            XCTAssertTrue(wait("label == %@", value: "Kept 1, marked 0", on: result, timeout: 15), app.debugDescription)
            XCTAssertTrue(wait("enabled == TRUE", on: delete, timeout: 10), app.debugDescription)
            app.typeKey(rtl ? .rightArrow : .leftArrow, modifierFlags: [])
            XCTAssertTrue(wait("label == %@", value: "Kept 1, marked 1", on: result, timeout: 15), app.debugDescription)
            app.terminate()
        }
        #endif
    }
}
