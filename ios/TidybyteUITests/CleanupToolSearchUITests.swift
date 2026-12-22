import XCTest

/// Exercises the real Cleanup screen without assuming a seeded photo library.
/// The Text Photos destination waits for an explicit scan, which this test never starts.
@MainActor
final class CleanupToolSearchUITests: XCTestCase {
    private let timeout: TimeInterval = 20

    private func launchCleanup(contentSize: String = "UICTContentSizeCategoryL") -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .photos)
        addUIInterruptionMonitor(withDescription: "Photos access") { alert in
            let allow = alert.buttons.matching(NSPredicate(
                format: "label CONTAINS[c] 'Allow' AND (label CONTAINS[c] 'Full' OR label CONTAINS[c] 'All Photos')"
            )).firstMatch
            guard allow.exists else { return false }
            allow.tap()
            return true
        }
        // Clear a previous language override, bypass the introduction and
        // force the local library even on builds with the Google source.
        app.launchArguments = [
            "-uitest-reset-onboarding", "-hasCompletedOnboarding", "YES",
            "-mediaSource", "iPhone", "-UIPreferredContentSizeCategoryName", contentSize
        ] + DynamicTypeUITests.englishLaunchArguments
        app.launch()

        let gate = app.buttons["Allow Access"].firstMatch
        XCTAssertTrue(gate.waitForExistence(timeout: timeout))
        for _ in 0..<6 where !gate.isHittable { app.swipeUp() }
        gate.tap()
        // An interaction, rather than an existence wait alone, triggers the
        // interruption monitor if the Photos prompt arrives after the tap.
        for _ in 0..<10 {
            if gate.waitForNonExistence(timeout: 1) { break }
            app.buttons["Swipe"].firstMatch.tap()
        }
        XCTAssertFalse(gate.exists)
        let cleanup = app.buttons["Cleanup"].firstMatch
        XCTAssertTrue(cleanup.waitForExistence(timeout: timeout))
        cleanup.tap()
        return app
    }

    func testCategoryMatchExplainsItsSourceAtLargestTextSize() {
        let app = launchCleanup(contentSize: "UICTContentSizeCategoryAccessibilityXXXL")
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: timeout))
        field.tap()
        // Dismiss the keyboard before probing the result's hit target.
        field.typeText("tickets keeping\n")
        let result = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier == %@ AND label CONTAINS %@",
            "cleanup.textPhotos", "Decide what's worth keeping"
        )).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: timeout))
        XCTAssertTrue(result.wait(for: \.isHittable, toEqual: true, timeout: timeout))
        XCTAssertGreaterThanOrEqual(result.frame.minX, app.frame.minX - 1)
        XCTAssertLessThanOrEqual(result.frame.maxX, app.frame.maxX + 1)
        XCTAssertGreaterThanOrEqual(result.frame.height, 44)
    }

    func testFilterByDescriptionRecoverFromNoMatchesAndOpenTool() {
        let app = launchCleanup()
        let field = app.searchFields.firstMatch
        // Cards can be exposed as other elements with the button trait.
        let elements = app.descendants(matching: .any)
        let duplicates = elements.matching(identifier: "cleanup.duplicates").firstMatch
        let textPhotos = elements.matching(identifier: "cleanup.textPhotos").firstMatch
        let reset = app.buttons["cleanup.showAll"].firstMatch

        XCTAssertTrue(field.waitForExistence(timeout: timeout))
        XCTAssertTrue(duplicates.waitForExistence(timeout: timeout))
        field.tap()
        field.typeText("receipts")
        XCTAssertTrue(textPhotos.waitForExistence(timeout: timeout))
        XCTAssertTrue(duplicates.waitForNonExistence(timeout: timeout))

        field.typeText("xyzzy")
        XCTAssertTrue(reset.waitForExistence(timeout: timeout))
        XCTAssertTrue(elements.matching(identifier: "cleanup.noMatches").firstMatch.exists)
        XCTAssertTrue(textPhotos.waitForNonExistence(timeout: timeout))
        // A short screen can put Show All behind the keyboard.
        if !reset.isHittable { field.typeText("\n") }
        XCTAssertTrue(reset.wait(for: \.isHittable, toEqual: true, timeout: timeout))
        reset.tap()
        XCTAssertTrue(reset.waitForNonExistence(timeout: timeout))
        XCTAssertTrue(duplicates.waitForExistence(timeout: timeout))

        field.tap()
        field.typeText("tickets")
        XCTAssertTrue(duplicates.waitForNonExistence(timeout: timeout))
        XCTAssertTrue(textPhotos.wait(for: \.isHittable, toEqual: true, timeout: timeout))
        textPhotos.tap()
        XCTAssertTrue(app.navigationBars["Text Photos"].waitForExistence(timeout: timeout))
    }
}
