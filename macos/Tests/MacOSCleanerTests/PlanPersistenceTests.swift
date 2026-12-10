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
        let decisions: [UserDecision] = [.undecided, .approved, .rejected, .alwaysDoThis, .neverDoThisHere]
        for final in decisions {
            var saves: [Task<Void, Never>] = []
            for decision in decisions + [final] {
                plan.actions[0].userDecision = decision
                model.plan = plan
                model.schedulePlanPersistence()
                saves.append(try XCTUnwrap(model.planSaveTask))
            }
            for save in saves { await save.value }
            let persisted = try await store.latestPlan(for: plan.scanSessionID)
            XCTAssertEqual(persisted?.actions.first?.userDecision, final)
        }
    }
}
