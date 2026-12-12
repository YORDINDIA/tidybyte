import StoreKitTest
import XCTest

/// Drives the Settings tip jar end to end against a local StoreKit session:
/// the three tips render with prices, and a purchase ends on the thank-you text.
@MainActor
final class TipJarUITests: XCTestCase {
    private let timeout: TimeInterval = 30
    private var session: SKTestSession!

    override func setUp() async throws {
        continueAfterFailure = false
        session = try SKTestSession(configurationFileNamed: "TipJar")
        session.resetToDefaultState()
        session.disableDialogs = true
        session.clearTransactions()
    }

    override func tearDown() async throws {
        session.clearTransactions()
        session = nil
    }

    func testTipPurchaseShowsThanks() throws {
        let app = XCUIApplication()
        app.launchArguments = ["-uitest-reset-onboarding"] + DynamicTypeUITests.englishLaunchArguments
        app.launch()

        let skip = app.buttons["Skip"]
        if skip.waitForExistence(timeout: timeout) {
            skip.tap()
            XCTAssertTrue(skip.waitForNonExistence(timeout: timeout), "onboarding must close")
        }

        let settings = app.tabBars.buttons["Settings"].exists ? app.tabBars.buttons["Settings"] : app.buttons["Settings"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: timeout))
        let settingsTitle = app.navigationBars["Settings"].firstMatch
        for _ in 0..<5 where !settingsTitle.exists {
            settings.tap()
            _ = settingsTitle.waitForExistence(timeout: 3)
        }
        XCTAssertTrue(settingsTitle.exists, "Settings must open")

        let smallTip = app.buttons.containing(NSPredicate(format: "label CONTAINS 'Small Coffee'")).firstMatch
        let unavailable = app.staticTexts["Tips are not available right now."]
        for _ in 0..<12 where !(smallTip.exists && smallTip.isHittable) && !unavailable.exists { app.swipeUp() }
        // GitHub's macOS runners cannot run the StoreKit test daemon (SKInternalErrorDomain Code=3).
        try XCTSkipIf(unavailable.exists && !smallTip.exists, "SKTestSession could not load TipJar.storekit on this runner")
        XCTAssertTrue(smallTip.waitForExistence(timeout: timeout), "the tip rows must load: \(app.debugDescription)")
        XCTAssertTrue(app.staticTexts["$0.99"].exists)
        XCTAssertTrue(app.staticTexts["$2.99"].exists)
        XCTAssertTrue(app.staticTexts["$4.99"].exists)
        add(XCTAttachment(screenshot: app.screenshot()).named("tip-jar"))

        smallTip.tap()
        XCTAssertTrue(app.staticTexts["Thank you for the coffee!"].waitForExistence(timeout: timeout))
        add(XCTAttachment(screenshot: app.screenshot()).named("tip-jar-thanked"))
    }
}

private extension XCTAttachment {
    func named(_ name: String) -> XCTAttachment {
        self.name = name
        lifetime = .keepAlways
        return self
    }
}
