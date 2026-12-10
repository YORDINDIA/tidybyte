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

    func testAlbumPickerKeepsWithoutAnAlbumAcrossAllLoadingAndResultStates() {
        let app = launch("albums")
        let samples = [("loading", "Loading albums"), ("empty", "No Albums"),
                       ("noSelection", "No Albums Yet"), ("limitedAlbums", "Albums Need Full Access"),
                       ("inaccessible", "No Photos Found"), ("populated", "Fixture album")]
        for (sample, marker) in samples {
            app.buttons[sample].tap()
            let content = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", marker)).firstMatch
            XCTAssertTrue(content.waitForExistence(timeout: 5), sample)
            let keep = app.buttons["Keep Without Album"]
            XCTAssertTrue(keep.isHittable, sample)
            keep.tap()
            let outcome = app.staticTexts["album-outcome"]
            let kept = XCTNSPredicateExpectation(predicate: NSPredicate(format: "label == %@", "Kept " + sample), object: outcome)
            XCTAssertEqual(XCTWaiter.wait(for: [kept], timeout: 5), .completed, sample)
            let dismissed = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == FALSE"), object: keep)
            XCTAssertEqual(XCTWaiter.wait(for: [dismissed], timeout: 5), .completed, sample)
        }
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

    func testRecentCleanupRowsShowTheirDateAndTimeInBothLayoutsAndAllSampledLocales() {
        let app = launch("activity")
        let formatter = DateFormatter()
        let start = Calendar.current.startOfDay(for: Date(timeIntervalSince1970: 1_700_000_000))
        for hour in [12, 13] {
            if hour != 12 { app.buttons["Next sample"].tap() }
            // The events are an hour apart on the same day. Date-only rows
            // lose that distinction in both the regular and large-type layout.
            let instant = start.addingTimeInterval(Double(hour) * 3_600)
            for identifier in ["en_US", "de_DE", "fr_FR"] {
                formatter.locale = Locale(identifier: identifier)
                formatter.dateStyle = .medium
                formatter.timeStyle = .short
                let label = formatter.string(from: instant)
                XCTAssertTrue(app.staticTexts[label].firstMatch.waitForExistence(timeout: 5), label)
            }
        }
    }

    func testSessionStatRowsExposeTheirTextAndHideDecorativeIconsInBothLayouts() {
        let app = launch("stats")
        for _ in 0..<2 {
            let group = app.descendants(matching: .any)["sample-stats"]
            XCTAssertTrue(group.images["Reference image"].waitForExistence(timeout: 5))
            // XCUI includes visual descendants under grouped rows. Ask the installed
            // accessibility provider which elements can actually receive focus.
            app.buttons["Probe accessibility"].tap()
            expectResult("Deleted=42|Reference image=", in: app)
            app.buttons["Next sample"].tap()
        }
    }

    func testLocalGridThumbnailsHaveAnIndependentWorkingDefaultPreviewAction() {
        let app = launch("local")
        for name in ["first.jpg", "second.jpg"] {
            let preview = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Preview photo")).firstMatch
            XCTAssertTrue(preview.waitForExistence(timeout: 5))
            let selectButtons = app.buttons.matching(identifier: "Select photo")
            XCTAssertEqual(selectButtons.count, 1)
            let select = selectButtons.element
            app.buttons["Probe accessibility"].tap()
            expectResult("Opened " + name, in: app)
            XCTAssertTrue(select.exists)
            select.tap()
            XCTAssertTrue(app.buttons["Deselect photo"].waitForExistence(timeout: 5))
            app.buttons["Next sample"].tap()
        }
    }

    func testSamePhotoShowsBeforeAndAfterThumbnailRevision() {
        let app = launch("thumbnail-revision")
        for state in ["Original photo", "Edited photo"] {
            XCTAssertTrue(app.staticTexts[state].waitForExistence(timeout: 5))
            let thumbnail = app.images["revision-thumbnail"]
            XCTAssertTrue(thumbnail.waitForExistence(timeout: 5), app.debugDescription)
            let screenshot = XCTAttachment(screenshot: app.screenshot())
            screenshot.name = state
            screenshot.lifetime = .keepAlways
            add(screenshot)
            if state == "Original photo" {
                app.buttons["Next sample"].tap()
            }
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
