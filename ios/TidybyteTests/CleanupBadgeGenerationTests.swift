import XCTest
@testable import Tidybyte

@MainActor
final class CleanupBadgeGenerationTests: XCTestCase {
    func testLibraryChangesOwnScanBadgesAcrossLateResultsAndRecreatedHomes() async {
        defer { ScanResults.resetForTesting() }
        for tool in [CleanupTool.duplicates, .similar, .blurry, .smartCategories] {
            let prunedTool: CleanupTool = tool == .duplicates ? .similar : .duplicates
            for changes in 0..<8 {
                ScanResults.resetForTesting()
                let monitor = LibraryChangeMonitor()
                let originalHome = CleanupHomeViewModel()
                let initialEpoch = ScanResults.epoch
                var generation = 0
                var expectedScan: Int? = 9
                ScanResults.record(tool, count: 9, epoch: initialEpoch)

                for step in 0..<3 {
                    let startedIn = generation
                    let startedAt = ScanResults.epoch
                    if changes & (1 << step) != 0 {
                        generation += 1
                        monitor.publishLibraryChange()
                        expectedScan = nil
                    }
                    XCTAssertEqual(monitor.generation, generation)
                    XCTAssertEqual(ScanResults.epoch, initialEpoch + generation)
                    XCTAssertEqual(ScanResults.counts[tool], expectedScan)

                    // The library observer has run, but no home has refreshed yet.
                    ScanResults.record(tool, count: 20 + step, epoch: startedAt)
                    if startedIn == generation { expectedScan = 20 + step }
                    ScanResults.record(tool, count: 40 + step, epoch: initialEpoch)
                    if generation == 0 { expectedScan = 40 + step }
                    XCTAssertEqual(ScanResults.counts[tool], expectedScan)

                    // Pruning a different tool has already published a current list count.
                    let prunedCount = 2 - step
                    ScanResults.record(prunedTool, count: prunedCount)
                    ScanResults.libraryChanged(to: monitor.generation)
                    XCTAssertEqual(ScanResults.epoch, initialEpoch + generation)

                    for home in [originalHome, CleanupHomeViewModel()] {
                        // With no change, returning to a loaded home reapplies scan results.
                        // A changed generation must clear its on-screen badges in sync itself.
                        if home.hasLoadedCounts, startedIn == generation { home.applyScanResults() }
                        await home.syncBadges(to: monitor.generation) {
                            XCTAssertEqual(home.info(for: tool)?.count, expectedScan)
                            XCTAssertEqual(home.info(for: prunedTool)?.count, prunedCount)
                            XCTAssertEqual(home.info(for: tool)?.isLoading, false)
                        }
                        XCTAssertEqual(home.info(for: tool)?.count, expectedScan)
                        XCTAssertEqual(home.info(for: prunedTool)?.count, prunedCount)
                        XCTAssertEqual(ScanResults.counts[tool], expectedScan)
                        XCTAssertEqual(ScanResults.counts[prunedTool], prunedCount)
                    }
                }
            }
        }
    }
}
