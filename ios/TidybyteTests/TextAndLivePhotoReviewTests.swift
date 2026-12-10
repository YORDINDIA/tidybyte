import XCTest
@testable import Tidybyte

@MainActor
final class TextAndLivePhotoReviewTests: XCTestCase {
    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(id: id, mediaType: .photo, creationDate: .distantPast, modificationDate: nil,
                     pixelWidth: 1, pixelHeight: 1, duration: 0, fileSize: 1, filename: nil,
                     isFavorite: false, isBurst: false, burstIdentifier: nil,
                     isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true)
    }

    func testRecognitionFailuresAndUnavailableImagesProduceSeparateCountsAndNotes() {
        let cases: [TextAmount?] = [
            nil, TextAmount(characterCount: 500, lineCount: 20, succeeded: false),
            TextAmount(characterCount: 15, lineCount: 1), TextAmount(characterCount: 80, lineCount: 1)
        ]
        for code in 0..<64 {
            let model = TextPhotosViewModel()
            var missing = 0, failed = 0
            var found: [String] = []
            var expected: [String] = []
            var digits = code
            for index in 0..<3 {
                let outcome = digits % cases.count
                digits /= cases.count
                let photo = asset("photo-\(index)")
                if outcome == 0 { missing += 1 }
                if outcome == 1 { failed += 1 }
                if outcome == 3 { expected.append(photo.id) }
                if let result = model.recordAnalysis(cases[outcome], for: photo) {
                    found.append(result.id)
                    XCTAssertEqual(result.characterCount, 80)
                }
                XCTAssertEqual(found, expected)
                XCTAssertEqual(model.skippedAnalysisCount, missing)
                XCTAssertEqual(model.failedAnalysisCount, failed)
                XCTAssertEqual(model.missingImageNote, missing == 0 ? nil :
                    L10n.format("%lld photo had no local analysis image.", fallback: "%lld photos had no local analysis image.", missing))
                XCTAssertEqual(model.failedRecognitionNote, failed == 0 ? nil :
                    L10n.format("%lld photo could not be analyzed.", fallback: "%lld photos could not be analyzed.", failed))
            }
        }
    }

    func testStartingANewTextScanClearsPriorErrorsAndAnalysisNotes() {
        let model = TextPhotosViewModel()
        for priorError in [nil, "", "Scan failed", "Deletion failed"] as [String?] {
            for failureCount in 0...3 {
                model.errorMessage = priorError
                for _ in 0..<failureCount {
                    _ = model.recordAnalysis(nil, for: asset("missing"))
                    _ = model.recordAnalysis(TextAmount(characterCount: 0, lineCount: 0, succeeded: false), for: asset("failed"))
                }
                model.beginScan()
                XCTAssertEqual(model.scanState, .scanning(0))
                XCTAssertNil(model.errorMessage)
                XCTAssertNil(model.missingImageNote)
                XCTAssertNil(model.failedRecognitionNote)
            }
        }
    }

    func testReopeningLivePhotoReviewPreservesUncheckedItemsUntilUndoRemovesTheirDecision() {
        let ids = ["a", "b", "c"]
        for markMask in 0..<8 {
            for uncheckMask in 0..<8 {
                var deck = LivePhotoReviewDeck(ids: ids)
                for index in ids.indices {
                    deck.decide(convert: markMask & (1 << index) != 0, shownIds: Set(ids))
                }
                let listed = ids.indices.filter { markMask & (1 << $0) != 0 }.map { ids[$0] }
                XCTAssertEqual(deck.openReview(), listed)
                for index in ids.indices where listed.contains(ids[index]) && uncheckMask & (1 << index) != 0 {
                    deck.toggle(ids[index])
                }
                XCTAssertEqual(deck.openReview(), listed)
                for index in ids.indices.reversed() {
                    deck.undo()
                    XCTAssertEqual(deck.openReview(), listed.filter { ids.prefix(index).contains($0) })
                }
                for id in ids {
                    deck.decide(convert: false, shownIds: [])
                    XCTAssertEqual(deck.openReview(), listed.filter { deck.decisions[$0] != nil })
                    if listed.contains(id) {
                        deck.toggle(id)
                        XCTAssertTrue(deck.markedIds.contains(id))
                    }
                }
            }
        }
    }

    func testOnlyTheShownLivePhotoCanBeMarkedForConversionWhileSkipAlwaysAdvances() {
        let ids = ["a", "b", "c"]
        for start in ids {
            for mask in 0..<8 {
                let shown = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
                var deck = LivePhotoReviewDeck(ids: ids, startingAt: start)
                while let id = deck.current {
                    XCTAssertEqual(deck.canConvert(shownIds: shown), shown.contains(id))
                    let previous = deck
                    deck.decide(convert: true, shownIds: shown)
                    if shown.contains(id) {
                        XCTAssertEqual(deck.decisions[id], true)
                    } else {
                        XCTAssertEqual(deck, previous)
                        deck.decide(convert: false, shownIds: shown)
                        XCTAssertEqual(deck.decisions[id], false)
                    }
                }
                XCTAssertFalse(deck.canConvert(shownIds: shown))
                XCTAssertEqual(Set(deck.markedIds), shown)
            }
        }
        XCTAssertEqual(SwipeStamps.livePhotoReview.failedLoadHint, "You can skip it. Convert is off until it shows.")
        XCTAssertEqual(SwipeStamps.session.failedLoadHint, "You can keep or skip it. Delete is off until it shows.")
    }
}
