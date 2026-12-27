import XCTest
@testable import Tidybyte

/// The launch-time and widget-refresh library passes yield to a user scan and to
/// a hot or short-of-memory device, and MetricKit reports are reduced to a
/// few local facts. The widget extension itself never reads the library: its
/// provider only decodes the App Group snapshot (`TidybyteStorageWidget.swift`).
@MainActor
final class BackgroundScanAndDiagnosticsTests: XCTestCase {
    // MARK: - Background scan gate

    func testGateWaitsForAUserScanWhateverTheDeviceState() {
        let levels: [ScanPacing.Level] = [
            .normal,
            .slowed(.lowPower, delay: ScanPacing.lowPowerDelay),
            .slowed(.thermal, delay: ScanPacing.thermalDelay),
            .halted(.thermal)
        ]
        for level in levels {
            XCTAssertTrue(BackgroundScanGate.shouldDefer(userScanRunning: true, level: level))
        }
    }

    func testGateWaitsForHeatAndMemoryButNotLowPowerAlone() {
        XCTAssertFalse(BackgroundScanGate.shouldDefer(userScanRunning: false, level: .normal))
        XCTAssertTrue(BackgroundScanGate.shouldDefer(userScanRunning: false, level: .halted(.thermal)))
        XCTAssertTrue(BackgroundScanGate.shouldDefer(
            userScanRunning: false, level: .slowed(.thermal, delay: ScanPacing.thermalDelay)
        ))
        XCTAssertTrue(BackgroundScanGate.shouldDefer(
            userScanRunning: false, level: .slowed(.memory, delay: ScanPacing.memoryDelay)
        ))
        XCTAssertFalse(BackgroundScanGate.shouldDefer(
            userScanRunning: false, level: .slowed(.lowPower, delay: ScanPacing.lowPowerDelay)
        ))
    }

    func testLibraryPassStartsAtOnceWhenNothingHoldsItBack() async {
        var checks = 0
        let coordinator = WidgetSnapshotCoordinator(
            statistics: { MediaLibraryStats() },
            photoAuthorization: { .authorized },
            shouldDeferLibraryWork: { checks += 1; return false },
            deferralPollInterval: .milliseconds(5)
        )
        let mayRun = await coordinator.waitUntilLibraryWorkMayRun()
        XCTAssertTrue(mayRun)
        XCTAssertEqual(checks, 1)
    }

    func testLibraryPassWaitsUntilTheScanEnds() async {
        var checks = 0
        let coordinator = WidgetSnapshotCoordinator(
            statistics: { MediaLibraryStats() },
            photoAuthorization: { .authorized },
            shouldDeferLibraryWork: { checks += 1; return checks < 4 },
            deferralPollInterval: .milliseconds(5)
        )
        let mayRun = await coordinator.waitUntilLibraryWorkMayRun()
        XCTAssertTrue(mayRun)
        XCTAssertEqual(checks, 4)
    }

    func testWaitingLibraryPassStopsWhenCancelled() async {
        let coordinator = WidgetSnapshotCoordinator(
            statistics: { MediaLibraryStats() },
            photoAuthorization: { .authorized },
            shouldDeferLibraryWork: { true },
            deferralPollInterval: .milliseconds(5)
        )
        let waiting = Task { await coordinator.waitUntilLibraryWorkMayRun() }
        try? await Task.sleep(for: .milliseconds(30))
        waiting.cancel()
        let mayRun = await waiting.value
        XCTAssertFalse(mayRun)
    }

    // MARK: - Call tree reduction

    /// A crash tree: the root of each thread is its innermost frame.
    private static let tree = Data(#"""
    {"callStackPerThread":true,"callStacks":[
      {"threadAttributed":true,"callStackRootFrames":[
        {"binaryName":"Tidybyte","sampleCount":1,"subFrames":[
          {"binaryName":"UIKitCore","sampleCount":1,"subFrames":[
            {"binaryName":"dyld","sampleCount":1}]}]}]},
      {"threadAttributed":false,"callStackRootFrames":[
        {"binaryName":"Tidybyte","sampleCount":1},
        {"binaryName":"libdispatch.dylib","sampleCount":1}]}
    ]}
    """#.utf8)

    func testRootFramesAreCountedByBinaryName() throws {
        let tree = try XCTUnwrap(CallStackTree(json: Self.tree))
        XCTAssertEqual(tree.rootFrames(), [
            .init(name: "Tidybyte", count: 2),
            .init(name: "libdispatch.dylib", count: 1)
        ])
        XCTAssertEqual(tree.rootFrames(limit: 1).count, 1)
    }

    func testHangSamplesWeightTheRootsAndThePath() throws {
        let json = Data(#"""
        {"callStacks":[{"threadAttributed":true,"callStackRootFrames":{"binaryName":"A","sampleCount":3,
          "subFrames":[{"binaryName":"B","sampleCount":1},{"binaryName":"C","sampleCount":2}]}},
         {"callStackRootFrames":[{"binaryName":"D","sampleCount":7}]}]}
        """#.utf8)
        let tree = try XCTUnwrap(CallStackTree(json: json))
        XCTAssertEqual(tree.rootFrames(), [
            .init(name: "D", count: 7),
            .init(name: "A", count: 3)
        ])
        XCTAssertEqual(tree.attributedThread()?.frames.map(\.binary), ["A", "C"])
    }

    func testCrashLeafIsTheInnermostFrameOfTheAttributedThread() {
        var bare = entry(0)
        bare.leaf = nil
        let crash = CrashDiagnosticsFormat.adding(callStackTree: Self.tree, to: bare)
        XCTAssertEqual(crash.leaf, "Tidybyte")
        XCTAssertEqual(crash.thread?.frames.map(\.binary), ["Tidybyte", "UIKitCore", "dyld"])

        // The frame order of the other kinds is not documented, so none is named.
        bare.kind = "hang"
        XCTAssertNil(CrashDiagnosticsFormat.adding(callStackTree: Self.tree, to: bare).leaf)

        let none = Data(#"{"callStacks":[{"callStackRootFrames":[{"binaryName":"A"}]}]}"#.utf8)
        XCTAssertNil(CallStackTree(json: none)?.attributedThread())
    }

    func testMalformedTreesKeepTheRestOfTheEntry() {
        for text in ["", "not json", "[]", "{}", #"{"callStacks":"x"}"#] {
            let data = Data(text.utf8)
            XCTAssertNil(CallStackTree(json: data), text)
            var expected = entry(3)
            expected.unparsedTreeBytes = data.count
            XCTAssertEqual(CrashDiagnosticsFormat.adding(callStackTree: data, to: entry(3)), expected, text)
        }
    }

    // MARK: - Entries and the file

    private func entry(_ index: Int) -> DiagnosticEntry {
        DiagnosticEntry(
            kind: "crash", date: Date(timeIntervalSince1970: Double(index)), appVersion: "1.4.3",
            osVersion: "iOS 17.2", detail: "n=\(index)", roots: ["Tidybyte:2", "libdispatch.dylib:1"], leaf: "Photos"
        )
    }

    func testLineIsOneCompactRow() {
        XCTAssertEqual(
            CrashDiagnosticsFormat.line(for: entry(0)),
            "1970-01-01T00:00:00Z crash v1.4.3 iOS 17.2 n=0 roots=Tidybyte:2,libdispatch.dylib:1 leaf=Photos"
        )
        var bare = entry(0)
        bare.roots = []
        bare.leaf = nil
        bare.detail = "a\nb"
        XCTAssertEqual(CrashDiagnosticsFormat.line(for: bare), "1970-01-01T00:00:00Z crash v1.4.3 iOS 17.2 a b roots=-")
    }

    func testKeepsTheNewestTwentyEntries() {
        let all = (0..<25).map(entry)
        let kept = CrashDiagnosticsFormat.capped(all)
        XCTAssertEqual(kept.count, 20)
        XCTAssertEqual(kept.first?.detail, "n=5")
        XCTAssertEqual(kept.last?.detail, "n=24")
        XCTAssertEqual(CrashDiagnosticsFormat.capped(all, limit: 0), [])
    }

    func testStoreKeepsTheLastTwentyAcrossAppends() throws {
        let directory = FileManager.default.temporaryDirectory
            .appending(path: "diagnostics-\(UUID().uuidString)", directoryHint: .isDirectory)
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = directory.appending(path: "MetricKitDiagnostics.json", directoryHint: .notDirectory)
        let store = CrashDiagnosticsStore(fileURL: file)

        XCTAssertEqual(CrashDiagnosticsStore.load(from: file), [])
        store.append((0..<15).map(entry))
        store.append((15..<25).map(entry))
        store.append([])

        let loaded = CrashDiagnosticsStore.load(from: file)
        XCTAssertEqual(loaded, (5..<25).map(entry))
    }

    func testUnreadableFileIsEmptyAndIsReplacedByTheNextAppend() throws {
        let directory = FileManager.default.temporaryDirectory
            .appending(path: "diagnostics-\(UUID().uuidString)", directoryHint: .isDirectory)
        defer { try? FileManager.default.removeItem(at: directory) }
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "MetricKitDiagnostics.json", directoryHint: .notDirectory)
        try Data("garbage".utf8).write(to: file)

        XCTAssertEqual(CrashDiagnosticsStore.load(from: file), [])
        CrashDiagnosticsStore(fileURL: file).append([entry(1)])
        XCTAssertEqual(CrashDiagnosticsStore.load(from: file), [entry(1)])
    }
}
