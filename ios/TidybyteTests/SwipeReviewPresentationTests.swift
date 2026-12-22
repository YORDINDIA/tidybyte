import SwiftData
import XCTest
@testable import Tidybyte

@MainActor
final class SwipeReviewPresentationTests: XCTestCase {
    func testReopeningEmptyDeckWithMarksPrioritizesReviewWithoutDeleting() async throws {
        let container = try ModelContainer(
            for: SwipeRecord.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true)
        )
        let model = SwipeSessionViewModel(filter: .allMedia, deckKey: "allMedia",
                                          photoService: PhotoLibraryService(), modelContext: container.mainContext)
        XCTAssertFalse(model.shouldOfferMarkedReview(hasAccess: true))
        model.pendingDeletionIds = ["saved"]
        model.allPhotosAlreadySwiped = true
        XCTAssertTrue(model.shouldOfferMarkedReview(hasAccess: true))
        XCTAssertFalse(model.shouldOfferMarkedReview(hasAccess: false))
        for reason in [PhotoLibraryEmptyReason.limitedNoSelection, .accessReturnedNothing] {
            model.emptyReason = reason
            XCTAssertFalse(model.shouldOfferMarkedReview(hasAccess: true))
        }
        model.emptyReason = nil
        model.isLoading = true
        XCTAssertFalse(model.shouldOfferMarkedReview(hasAccess: true))
        model.isLoading = false
        await model.endSession()
        XCTAssertTrue(model.showCompletion)
        XCTAssertFalse(model.shouldOfferMarkedReview(hasAccess: true))
        XCTAssertEqual(model.pendingDeletionIds, ["saved"])
        XCTAssertTrue(model.needsDeletionDecision)
    }

    func testActionBarKeepsAllFiveTouchTargetsInsideTheInsets() {
        for windowWidth: CGFloat in [320, 375, 390, 466, 669, 744, 1024] {
            let available = windowWidth - 2 * Spacing.lg
            for diameter: CGFloat in [40, 60, 78, 90, 140] {
                let row = SwipeActionMetrics(width: available, preferredDiameter: diameter)
                XCTAssertGreaterThanOrEqual(row.secondary, 44)
                XCTAssertGreaterThanOrEqual(row.primary, row.secondary)
                XCTAssertLessThanOrEqual(row.primary, ScaledSize.actionButton * ScaledSize.maxScale)
                XCTAssertGreaterThanOrEqual(row.spacing, Spacing.xs)
                let used = 2 * row.primary + 3 * row.secondary + 4 * row.spacing
                XCTAssertLessThanOrEqual(used, available)
            }
        }
    }
}
