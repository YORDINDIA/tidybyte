@testable import MacOSCleanerCore
@testable import MacOSCleanerMCPLibrary
import XCTest

final class MCPFindingAuditTests: XCTestCase {
    func testFindingResolutionRequiresUnambiguousPrefix() throws {
        let first = makeFinding(id: "12345678-first")
        let second = makeFinding(id: "12345678-second")
        let findings = [first, second]

        XCTAssertThrowsError(try MCPKit.finding(matching: "12345678", in: findings)) { error in
            guard let error = error as? MCPError, case .ambiguousFindingID(let prefix) = error else {
                return XCTFail("Expected an ambiguous finding error, got \(error)")
            }
            XCTAssertEqual(prefix, "12345678")
        }
        XCTAssertEqual(try MCPKit.finding(matching: "12345678-f", in: findings).id, first.id)
        XCTAssertEqual(try MCPKit.finding(matching: second.id, in: findings).id, second.id)
        XCTAssertThrowsError(try MCPKit.finding(matching: "87654321", in: findings))
    }

    func testExecutionDoesNotStampActionsThatNeverRan() {
        var plan = Plan.empty(sessionID: "session")
        let pending = PlannedAction(
            id: "pending", planID: plan.id, actionType: .cloneDeduplicate, targets: [], destination: nil,
            status: .proposed, risk: .low, confidence: 0.9, reason: "Fixture",
            userDecision: .undecided, executedAt: nil, findingID: nil
        )
        var approved = pending
        approved.status = .approved
        approved.userDecision = .approved
        plan.actions = [pending]
        let stopped = ExecutionSummary(logs: [], undoRecords: [], failures: ["Cancelled"], failedActionIDs: [])

        let updated = MCPKit.updatedPlanAfterExecution(plan: plan, approved: [approved], summary: stopped)

        XCTAssertEqual(updated.actions.first?.status, pending.status)
        XCTAssertEqual(updated.actions.first?.userDecision, .undecided)
        XCTAssertNil(updated.actions.first?.executedAt)
        XCTAssertNotEqual(updated.status, .completed)
    }

    private func makeFinding(id: String) -> Finding {
        Finding(id: id, scanSessionID: "session", category: .duplicate, severity: .low, confidence: 0.9,
                bytesReclaimable: 1, summary: "Fixture", evidence: [:], targetFileIDs: [])
    }
}
