import UIKit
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

    /// The center lies inside the fixture's colored oval, away from clipped edges.
    private func thumbnailCenterRGB(_ thumbnail: XCUIElement) -> [Int]? {
        guard let image = UIImage(data: thumbnail.screenshot().pngRepresentation)?.cgImage,
              let center = image.cropping(to: CGRect(x: CGFloat(image.width / 2), y: CGFloat(image.height / 2), width: 1, height: 1)) else {
            return nil
        }
        var rgba = [UInt8](repeating: 0, count: 4)
        return rgba.withUnsafeMutableBytes { bytes -> [Int]? in
            let format = CGBitmapInfo.byteOrder32Big.rawValue | CGImageAlphaInfo.premultipliedLast.rawValue
            guard let context = CGContext(data: bytes.baseAddress, width: 1, height: 1, bitsPerComponent: 8,
                                          bytesPerRow: 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: format) else {
                return nil
            }
            context.draw(center, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            return (0..<3).map { Int(bytes[$0]) }
        }
    }

    private func expectThumbnailPixels(_ thumbnail: XCUIElement, edited: Bool) {
        let deadline = Date().addingTimeInterval(15)
        var observed: [Int]?
        var matches = false
        repeat {
            if thumbnail.exists, let rgb = thumbnailCenterRGB(thumbnail) {
                observed = rgb
                let (red, green, blue) = (rgb[0], rgb[1], rgb[2])
                matches = edited
                    ? green >= red + 65 && blue >= red + 65
                    : red >= green + 65 && red >= blue + 65
            }
            if !matches { RunLoop.current.run(until: Date().addingTimeInterval(0.05)) }
        } while !matches && Date() < deadline
        if !matches {
            let screenshot = XCTAttachment(screenshot: thumbnail.screenshot())
            screenshot.name = "Unexpected thumbnail pixels"
            screenshot.lifetime = .keepAlways
            add(screenshot)
        }
        XCTAssertTrue(matches, "Expected \(edited ? "edited" : "original") pixels, observed \(String(describing: observed))")
    }

    func testRealPhotoKitEditRefreshesTheMountedThumbnail() throws {
        #if !targetEnvironment(simulator)
        throw XCTSkip("The PhotoKit edit uses photos created only in the simulator.")
        #else
        continueAfterFailure = false
        let app = XCUIApplication()
        app.resetAuthorizationStatus(for: .photos)
        app.launchArguments = ["-uitest-reset-onboarding", "-uitest-photo-review", "edit"]
            + DynamicTypeUITests.englishLaunchArguments
        app.launch()
        let prepare = app.buttons["prepare-photo-review"]
        XCTAssertTrue(prepare.waitForExistence(timeout: 10))
        prepare.tap()
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.alerts.buttons.matching(NSPredicate(
            format: "label CONTAINS[c] 'Allow' AND (label CONTAINS[c] 'Full' OR label CONTAINS[c] 'All Photos')"
        )).firstMatch
        if allow.waitForExistence(timeout: 6) { allow.tap() }

        let thumbnail = app.descendants(matching: .any)["photokit-thumbnail"]
        XCTAssertTrue(thumbnail.waitForExistence(timeout: 15), app.debugDescription)
        expectThumbnailPixels(thumbnail, edited: false)
        let before = XCTAttachment(screenshot: app.screenshot())
        before.name = "PhotoKit original"
        before.lifetime = .keepAlways
        add(before)

        app.buttons["edit-simulator-photo"].tap()
        XCTAssertTrue(app.staticTexts["PhotoKit edit saved"].waitForExistence(timeout: 10), app.debugDescription)
        // Same mounted view and asset identifier. The real PhotoKit change
        // notification must invalidate the cached image and update this view.
        expectThumbnailPixels(thumbnail, edited: true)
        let after = XCTAttachment(screenshot: app.screenshot())
        after.name = "PhotoKit edited"
        after.lifetime = .keepAlways
        add(after)
        #endif
    }

    func testSamePhotoShowsBeforeAndAfterThumbnailRevision() {
        let app = launch("thumbnail-revision")
        for (state, edited) in [("Original photo", false), ("Edited photo", true)] {
            XCTAssertTrue(app.staticTexts[state].waitForExistence(timeout: 5))
            let thumbnail = app.images["revision-thumbnail"]
            XCTAssertTrue(thumbnail.waitForExistence(timeout: 5), app.debugDescription)
            expectThumbnailPixels(thumbnail, edited: edited)
            let screenshot = XCTAttachment(screenshot: app.screenshot())
            screenshot.name = state
            screenshot.lifetime = .keepAlways
            add(screenshot)
            if !edited {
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
