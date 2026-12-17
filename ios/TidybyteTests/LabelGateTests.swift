import Vision
import XCTest
@testable import Tidybyte

final class LabelGateTests: XCTestCase {

    private struct FakeLabel: LabelObservation {
        let identifier: String
        let confidence: Float
        var hasPrecisionRecallCurve = false
        var curvePasses = false

        func hasMinimumPrecision(_ precision: Float, forRecall recall: Float) -> Bool {
            curvePasses
        }
    }

    private func label(_ identifier: String, _ confidence: Float,
                       curve: Bool = false, curvePasses: Bool = false) -> FakeLabel {
        FakeLabel(identifier: identifier, confidence: confidence,
                  hasPrecisionRecallCurve: curve, curvePasses: curvePasses)
    }

    // MARK: - Curve and leaf rules

    func testCurvePassCountsAtAnyConfidence() {
        let scores = LabelGate.scores(for: [label("dog", 0.10, curve: true, curvePasses: true)])
        XCTAssertEqual(scores["pets"], 0.10)
    }

    func testMappedLeafAtFiftyPassesEvenWhenCurveFails() {
        let scores = LabelGate.scores(for: [label("dog", 0.50, curve: true, curvePasses: false)])
        XCTAssertEqual(scores["pets"], 0.50)
    }

    func testMappedLeafAt049FailsWhenCurveFails() {
        let scores = LabelGate.scores(for: [label("dog", 0.49, curve: true, curvePasses: false)])
        XCTAssertNil(scores["pets"])
    }

    // MARK: - No curve: category floor

    func testWithoutCurveTheCategoryFloorDecides() {
        XCTAssertEqual(LabelGate.scores(for: [label("dog", 0.50)])["pets"], 0.50)
        XCTAssertNil(LabelGate.scores(for: [label("dog", 0.49)])["pets"])
    }

    // MARK: - Excluded parents

    func testExcludedParentsNeverScoreEvenAtNinetyNine() {
        for identifier in ["animal", "mammal", "bird", "sport", "people", "ball", "recreation"] {
            let scores = LabelGate.scores(for: [label(identifier, 0.99, curve: true, curvePasses: true)])
            XCTAssertTrue(scores.isEmpty, identifier)
        }
    }

    func testLabelsOutsideTheTableScoreNothing() {
        XCTAssertTrue(LabelGate.scores(for: [label("quantum_computing", 0.99, curve: true, curvePasses: true)]).isEmpty)
    }

    // MARK: - Scores

    func testHighestPassingConfidenceWinsPerCategory() {
        let scores = LabelGate.scores(for: [label("dog", 0.60), label("hound", 0.80)])
        XCTAssertEqual(scores["pets"], 0.80)
    }

    // MARK: - Ball sports fallback

    func testBallSportsNeedsBallAndSportAtThirtyPercent() {
        XCTAssertEqual(LabelGate.scores(for: [label("ball", 0.40), label("sport", 0.35)])["ball_sports"], 0.35)
        XCTAssertNil(LabelGate.scores(for: [label("ball", 0.90), label("sport", 0.20)])["ball_sports"])
        XCTAssertNil(LabelGate.scores(for: [label("ball", 0.90)])["ball_sports"])
    }

    func testBallSportsYieldsToASpecificSport() {
        let scores = LabelGate.scores(for: [label("ball", 0.90), label("sport", 0.90), label("soccer", 0.70)])
        XCTAssertEqual(scores["sport_soccer"], 0.70)
        XCTAssertNil(scores["ball_sports"])
    }

    /// Only an enabled sport_* category suppresses the fallback. Football is
    /// disabled in v1, so a football label must not hide a ball photo.
    func testDisabledSportDoesNotSuppressBallSports() {
        let scores = LabelGate.scores(for: [label("ball", 0.90), label("sport", 0.90), label("football", 0.60)])
        XCTAssertEqual(scores["ball_sports"], 0.90)
    }

    // MARK: - Vision type

    func testVisionObservationsConformToTheGate() {
        let observations: [VNClassificationObservation] = []
        XCTAssertTrue(LabelGate.scores(for: observations).isEmpty)
    }
}
