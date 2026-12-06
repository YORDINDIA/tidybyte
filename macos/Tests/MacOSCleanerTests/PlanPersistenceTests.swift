@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

@MainActor
final class PlanPersistenceTests: XCTestCase {
    func testPlanPersistenceDebounceKeepsLatestRevision() async throws {
        let store = try SQLiteStore.inMemory()
        let memory = MemoryEngine(store: store)
        let model = AppViewModel(
            store: store,
            keychain: KeychainStore(inMemory: true),
            memory: memory,
            orchestrator: ScanOrchestrator(store: store, memory: memory),
            executor: TestFixtures.makeExecutor(store: store),
            undoService: UndoManagerService(store: store, memory: memory),
            reportGenerator: ReportGenerator(store: store),
            notifications: NotificationScheduler(),
            planner: PlannerAgent(),
            defaults: makeIsolatedDefaults()
        )
        var plan = Plan.empty(sessionID: "persistence-session")
        plan.actions = [PlannedAction(
            id: "action", planID: plan.id, actionType: .tag, targets: [], status: .proposed,
            risk: .low, confidence: 1, reason: "test", userDecision: .undecided
        )]
        model.plan = plan
        model.schedulePlanPersistence()

        plan.actions[0].userDecision = .approved
        model.plan = plan
        model.schedulePlanPersistence()

        try await Task.sleep(for: .milliseconds(700))
        let persisted = try await store.latestPlan(for: plan.scanSessionID)
        XCTAssertEqual(persisted?.actions.first?.userDecision, .approved)
    }
}
