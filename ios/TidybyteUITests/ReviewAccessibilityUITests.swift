import XCTest

@MainActor
final class ReviewAccessibilityUITests: XCTestCase {
    private func launch(_ example: String) -> XCUIApplication {
        continueAfterFailure = false
        let app = XCUIApplication()
        app.launchArguments = ["-uitest-reset-onboarding", "-uitest-review-accessibility", example]
            + DynamicTypeUITests.englishLaunchArguments
        app.launch()
        return app
    }

    private func expectResult(_ value: String, in app: XCUIApplication,
                              file: StaticString = #filePath, line: UInt = #line) {
        let output = app.staticTexts["probe-result"]
        let changed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", value), object: output)
        XCTAssertEqual(XCTWaiter.wait(for: [changed], timeout: 5), .completed,
                       "Expected \(value). \(app.debugDescription)", file: file, line: line)
    }

    func testLivePhotoReviewButtonsExposeEachPhotosDateAndSizeWithTheSwipeInstructionAsAHint() {
        let app = launch("live")
        for (year, size, name) in [("2020", "2", "first.jpg"), ("2023", "7", "second.jpg")] {
            let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", year)).firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 5))
            XCTAssertTrue(row.label.range(of: size + #"\s*MB"#, options: .regularExpression) != nil, row.label)
            XCTAssertFalse(row.label.contains("Review with Swipe"))
            app.buttons["Probe accessibility"].tap()
            expectResult("Review with Swipe", in: app)
            row.tap()
            expectResult("Opened " + name, in: app)
            app.buttons["Next sample"].tap()
        }
    }

    func testCompactBurstSummaryExposesTheSingularAndPluralGroupCountsAtAccessibilitySize() {
        let app = launch("bursts")
        for headline in ["1 burst group", "3 burst groups"] {
            XCTAssertTrue(app.staticTexts[headline].waitForExistence(timeout: 5))
            app.buttons["Next sample"].tap()
        }
    }

    func testSessionStatRowsExposeTheirTextAndHideDecorativeIconsInBothLayouts() {
        let app = launch("stats")
        for _ in 0..<2 {
            let group = app.descendants(matching: .any)["sample-stats"]
            XCTAssertTrue(group.staticTexts["Deleted"].waitForExistence(timeout: 5))
            XCTAssertTrue(group.staticTexts["42"].exists)
            XCTAssertTrue(group.images["Reference image"].exists)
            XCTAssertEqual(group.images.count, 1, group.debugDescription)
            app.buttons["Next sample"].tap()
        }
    }

    func testLocalGridThumbnailsHaveAnIndependentWorkingDefaultPreviewAction() {
        let app = launch("local")
        for name in ["first.jpg", "second.jpg"] {
            let preview = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Preview photo")).firstMatch
            XCTAssertTrue(preview.waitForExistence(timeout: 5))
            let select = app.buttons["Select photo"]
            XCTAssertTrue(select.exists)
            app.buttons["Probe accessibility"].tap()
            expectResult("Opened " + name, in: app)
            XCTAssertTrue(select.exists)
            select.tap()
            XCTAssertTrue(app.buttons["Deselect photo"].waitForExistence(timeout: 5))
            app.buttons["Next sample"].tap()
        }
    }

    func testCloudPhotoAndVideoTilesOfferSeparatePreviewAndSelectionActions() {
        let app = launch("cloud")
        for (kind, name) in [("photo", "first.jpg"), ("video", "second.jpg")] {
            let preview = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Preview " + kind)).firstMatch
            XCTAssertTrue(preview.waitForExistence(timeout: 5))
            let selection = app.buttons[name]
            XCTAssertTrue(selection.exists)
            XCTAssertFalse(selection.isSelected)
            app.buttons["Probe accessibility"].tap()
            expectResult("Opened " + name, in: app)
            XCTAssertFalse(selection.isSelected)
            selection.tap()
            XCTAssertTrue(selection.isSelected)
            app.buttons["Next sample"].tap()
        }
    }
}
