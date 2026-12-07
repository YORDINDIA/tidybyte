import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

extension MacAppScanTests {
    func testScanSetupPersistsEditsOnlyWhenCommitted() throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: "ScanDraft-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: folder) }
        for mode in [ScanMode.selectedFolders, .developerCleanup] {
            for posture in CleanupPosture.allCases {
                for commit in [false, true] {
                    let defaults = makeIsolatedDefaults()
                    let (model, _) = try makeModel(defaults: defaults)
                    model.selectedMode = .homeFolder
                    model.saveSettings()
                    let initial = ScanSetupDraft(model: model)
                    var draft = initial
                    draft.mode = mode
                    draft.folders = [folder]
                    draft.posture = posture
                    draft.includeAI.toggle()
                    if commit { draft.commit(to: model) }
                    let expected = commit ? draft : initial
                    XCTAssertEqual(ScanSetupDraft(model: model), expected)
                    XCTAssertEqual(defaults.string(forKey: "selectedMode"), expected.mode.rawValue)
                    let paths = expected.folders.map { $0.standardizedFileURL.path }
                    XCTAssertEqual(defaults.stringArray(forKey: "selectedFolderPaths"), paths)
                    XCTAssertEqual(defaults.string(forKey: "cleanupPosture"), expected.posture.rawValue)
                    XCTAssertEqual(defaults.bool(forKey: "includeAI"), expected.includeAI)
                }
            }
        }
    }

    func testClearAllDataDrainsEveryEarlierSettingsSave() async throws {
        for savedPrefix in 0...4 {
            let (model, store) = try makeModel()
            var earlier: [Task<Void, Never>] = []
            for edit in 1...4 {
                model.cleanup.settings.largeMegabytes = Double(10 + edit)
                let pending = try XCTUnwrap(model.cleanup.settingsSaveTask)
                earlier.append(pending)
                if edit == savedPrefix {
                    await pending.value
                    let saved = try await store.loadCleanupState(CleanupSettings.self, key: "settings")
                    XCTAssertEqual(saved?.largeMegabytes, Double(10 + edit))
                }
            }
            await model.clearAllData()
            for save in earlier { await save.value }
            let cleared = try await store.loadCleanupState(CleanupSettings.self, key: "settings")
            XCTAssertNil(cleared)
            XCTAssertEqual(model.cleanup.settings, CleanupSettings())
            model.cleanup.settings.largeMegabytes = 100
            await model.cleanup.settingsSaveTask?.value
            let fresh = try await store.loadCleanupState(CleanupSettings.self, key: "settings")
            XCTAssertEqual(fresh, model.cleanup.settings)
        }
    }

    func testNonemptyNaturalLanguageFilterReplacesTheSavedPlan() async throws {
        for count in 1...3 {
            let (model, store) = try makeModel()
            var original = Plan.empty(sessionID: "filter-\(count)")
            for index in 0..<(count * 2) {
                original.actions.append(PlannedAction(
                    id: "action-\(index)", planID: original.id, actionType: .inspectOnly, targets: ["file-\(index)"],
                    destination: nil, status: .proposed, risk: index.isMultiple(of: 2) ? .low : .high,
                    confidence: 0.9, reason: "fixture", userDecision: .undecided, executedAt: nil, findingID: nil))
            }
            try await store.savePlan(original)
            model.plan = original
            let safeIDs = stride(from: 0, to: count * 2, by: 2).map { "action-\($0)" }
            for (command, expected) in [("be safe", safeIDs), ("show everything", original.actions.map(\.id))] {
                model.naturalLanguageCommand = command
                let applied = await model.applyNaturalLanguageCommand()
                XCTAssertTrue(applied)
                XCTAssertEqual(model.plan?.actions.map(\.id), expected)
                await model.planSaveTask?.value
                let saved = try await store.latestPlan(for: original.scanSessionID)
                XCTAssertEqual(saved?.actions.map(\.id), expected)
            }
        }
    }

    func testTimelineStaysLoadingUntilEveryOverlappingReadReturns() async throws {
        for order in [[0, 1], [1, 0], [0, 2, 1], [2, 1, 0]] {
            let (model, _) = try makeModel()
            let gates = order.map { _ in AsyncStream<Void>.makeStream() }
            defer { gates.forEach { $0.continuation.finish() } }
            var started = 0
            let loads = gates.map { gate in
                Task {
                    await model.loadStorageTimeline { _ in
                        started += 1
                        for await _ in gate.stream { }
                        return nil
                    }
                }
            }
            try await waitUntil { started == loads.count }
            XCTAssertTrue(model.isLoadingTimeline)
            for (completed, index) in order.enumerated() {
                gates[index].continuation.finish()
                await loads[index].value
                XCTAssertEqual(model.isLoadingTimeline, completed + 1 < loads.count)
            }
        }
    }
}
