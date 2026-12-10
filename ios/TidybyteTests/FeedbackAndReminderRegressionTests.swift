import MessageUI
import Photos
import XCTest
@testable import Tidybyte

@MainActor
final class FeedbackAndReminderRegressionTests: XCTestCase {
    func testAccountAvailabilitySelectsAComposerOrDisplaysTheAddress() {
        for first in [false, true] {
            for second in [false, true] {
                var feedback = FeedbackComposer()
                var builds = 0
                func draft() -> MailDraft {
                    builds += 1
                    return MailDraft(subject: "Fixture", body: "Feedback")
                }
                for canSend in [first, second] {
                    let prior = builds
                    feedback.begin(canSend: canSend, draft: draft())
                    XCTAssertEqual(builds - prior, canSend ? 1 : 0)
                    XCTAssertEqual(feedback.draft?.subject, canSend ? "Fixture" : nil)
                    XCTAssertEqual(feedback.status, canSend ? .ready : .noAccount)
                    XCTAssertEqual(feedback.detail.contains(FeedbackMail.address), !canSend)
                }
            }
        }
    }

    func testMailResultAndDelegateErrorPreserveRetryUntilDeliveryFinishes() {
        let outcomes: [MFMailComposeResult] = [.cancelled, .saved, .sent, .failed]
        for result in outcomes {
            for hasError in [false, true] {
                var feedback = FeedbackComposer()
                let draft = MailDraft(subject: "Fixture", body: "Feedback")
                feedback.begin(canSend: true, draft: draft)
                var shouldClose: Bool?
                let delegate = MailComposeView.Coordinator { shouldClose = feedback.finish($0) }
                delegate.complete(result, error: hasError ? NSError(domain: "fixture", code: 1) : nil)
                let failed = result == .failed || hasError
                XCTAssertNil(feedback.draft)
                XCTAssertEqual(shouldClose, !failed)
                XCTAssertEqual(feedback.status, failed ? .failed : .ready)
                XCTAssertEqual(feedback.detail.contains(FeedbackMail.address), failed)
                if failed {
                    feedback.begin(canSend: false, draft: draft)
                    XCTAssertEqual(feedback.status, .noAccount)
                    XCTAssertNil(feedback.draft)
                    feedback.begin(canSend: true, draft: draft)
                    XCTAssertEqual(feedback.status, .ready)
                    XCTAssertEqual(feedback.draft?.body, draft.body)
                    delegate.complete(.sent, error: nil)
                    XCTAssertEqual(shouldClose, true)
                }
            }
        }
    }

    func testReminderCopyRefreshesWithEveryLegacyMigrationFlagAndWeekday() async {
        let defaults = UserDefaults.standard
        let v2 = "reminderCopyMigratedV2", v3 = "reminderCopyMigratedV3"
        let keys = [v2, v3, AppPreferences.Key.cleanupRemindersEnabled, AppPreferences.Key.reminderWeekday]
        let previous = keys.map { defaults.object(forKey: $0) }
        defer {
            for (key, value) in zip(keys, previous) {
                if let value { defaults.set(value, forKey: key) } else { defaults.removeObject(forKey: key) }
            }
        }

        AppPreferences.saveRemindersEnabled(true)
        for old in [false, true] {
            for newer in [false, true] {
                for day in 1...7 {
                    defaults.set(old, forKey: v2)
                    defaults.set(newer, forKey: v3)
                    AppPreferences.saveReminderWeekday(day)
                    var received: [Int] = []
                    let coordinator = WidgetSnapshotCoordinator(photoAuthorization: { .denied }, replaceReminder: { snapshot, weekday in
                        XCTAssertNil(snapshot)
                        received.append(weekday)
                    })
                    await coordinator.refreshReminder()
                    XCTAssertEqual(received, [day], "V2=\(old), V3=\(newer), weekday=\(day)")
                }
            }
        }
    }
}
