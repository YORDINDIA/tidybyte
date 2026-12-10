import XCTest
@testable import Tidybyte

@MainActor
final class CleanupBadgeGenerationTests: XCTestCase {
    func testOnlyScansStartedAfterTheLastLiveListUpdateCanReplaceItsHomeBadge() {
        defer { ScanResults.resetForTesting() }
        for tool in [CleanupTool.duplicates, .similar, .blurry, .smartCategories, .textPhotos] {
            for remaining in [0, 5, 10] {
                for changeBeforeRescan in [false, true] {
                    for repeatCount in [false, true] {
                        for olderFinishesFirst in [false, true] {
                            ScanResults.resetForTesting()
                            let beforeDeletion = ScanResults.captureStart(for: tool)
                            ScanResults.record(tool, count: remaining)
                            let afterDeletion = ScanResults.captureStart(for: tool)
                            if repeatCount {
                                // Different live membership can have the same cardinality.
                                ScanResults.record(tool, count: remaining)
                            }
                            if changeBeforeRescan { ScanResults.libraryChanged(to: 1) }
                            XCTAssertEqual(ScanResults.counts[tool], remaining)
                            let fresh = ScanResults.captureStart(for: tool)
                            ScanResults.record(.chatMedia, count: 17)
                            if olderFinishesFirst {
                                ScanResults.record(count: 100, from: beforeDeletion)
                                XCTAssertEqual(ScanResults.counts[tool], remaining)
                            }
                            let rescanned = remaining + 7
                            ScanResults.record(count: rescanned, from: fresh)
                            if !olderFinishesFirst { ScanResults.record(count: 100, from: beforeDeletion) }
                            if repeatCount || changeBeforeRescan { ScanResults.record(count: 101, from: afterDeletion) }

                            let home = CleanupHomeViewModel()
                            home.applyScanResults()
                            XCTAssertEqual(home.info(for: tool)?.count, rescanned)
                            // A later notification expires the scan and cannot resurrect
                            // the obsolete derived badge. A different live list is independent.
                            ScanResults.libraryChanged(to: changeBeforeRescan ? 2 : 1)
                            home.applyScanResults()
                            XCTAssertNil(home.info(for: tool)?.count)
                            XCTAssertEqual(home.info(for: .chatMedia)?.count, 17)
                        }
                    }
                }
            }
        }
    }

    func testLibraryChangesOwnScanBadgesAcrossLateResultsAndRecreatedHomes() async {
        defer { ScanResults.resetForTesting() }
        for tool in [CleanupTool.duplicates, .similar, .blurry, .smartCategories] {
            let prunedTool: CleanupTool = tool == .duplicates ? .similar : .duplicates
            for changes in 0..<8 {
                ScanResults.resetForTesting()
                let monitor = LibraryChangeMonitor()
                let originalHome = CleanupHomeViewModel()
                let initialScan = ScanResults.captureStart(for: tool)
                var generation = 0
                var expectedScan: Int? = 9
                ScanResults.record(count: 9, from: initialScan)

                for step in 0..<3 {
                    let startedIn = generation
                    let startedAt = ScanResults.captureStart(for: tool)
                    if changes & (1 << step) != 0 {
                        generation += 1
                        monitor.publishLibraryChange()
                        expectedScan = nil
                    }
                    XCTAssertEqual(monitor.generation, generation)
                    XCTAssertEqual(ScanResults.epoch, initialScan.epoch + generation)
                    XCTAssertEqual(ScanResults.counts[tool], expectedScan)

                    // The library observer has run, but no home has refreshed yet.
                    ScanResults.record(count: 20 + step, from: startedAt)
                    if startedIn == generation { expectedScan = 20 + step }
                    ScanResults.record(count: 40 + step, from: initialScan)
                    if generation == 0 { expectedScan = 40 + step }
                    XCTAssertEqual(ScanResults.counts[tool], expectedScan)

                    // Pruning a different tool has already published a current list count.
                    let prunedCount = 2 - step
                    ScanResults.record(prunedTool, count: prunedCount)
                    ScanResults.libraryChanged(to: monitor.generation)
                    XCTAssertEqual(ScanResults.epoch, initialScan.epoch + generation)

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
