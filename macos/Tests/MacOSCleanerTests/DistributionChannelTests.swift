@testable import MacOSCleanerAppKit
import MacOSCleanerCore
import XCTest

@MainActor
final class DistributionChannelTests: XCTestCase {
    func testPlannerCommandAvailabilityInEveryLanguage() async {
        #if APP_STORE
            XCTAssertFalse(DistributionChannel.supportsAdvanced)
            let expectedPlannerIDs: [String] = []
        #else
            XCTAssertTrue(DistributionChannel.supportsAdvanced)
            let expectedPlannerIDs = ["ask"]
        #endif
        let languages: [AppLanguage?] = [nil] + AppLanguage.allCases
        for language in languages {
            let commands = CommandPaletteView.commands(language: language)
            let plannerIDs = commands.compactMap { command -> String? in
                if case .planner = command.action { return command.id }
                return nil
            }
            XCTAssertEqual(plannerIDs, expectedPlannerIDs, language?.rawValue ?? "no override")
            XCTAssertTrue(commands.contains { $0.id == "scan" }, language?.rawValue ?? "no override")
        }
    }
}
