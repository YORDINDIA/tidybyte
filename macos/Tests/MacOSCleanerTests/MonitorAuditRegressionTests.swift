import XCTest
@testable import MacOSCleanerCore

final class MonitorAuditRegressionTests: XCTestCase {
    func testMixedCounterResetStartsANewCPUBaseline() {
        let before = HostProbes.CPUTicks(user: 100, system: 500, idle: 100)
        let reset = HostProbes.CPUTicks(user: 350, system: 400, idle: 100)
        let gap = HostProbes.cpuReading(ticks: reset, previous: before, logicalCores: 1)
        XCTAssertEqual(gap.userPercent, 0)
        XCTAssertEqual(gap.usagePercent, 0)
        let next = HostProbes.CPUTicks(user: 355, system: 410, idle: 105)
        let valid = HostProbes.cpuReading(ticks: next, previous: reset, logicalCores: 1)
        XCTAssertEqual(valid.userPercent, 25)
        XCTAssertEqual(valid.systemPercent, 50)
        XCTAssertEqual(valid.idlePercent, 25)
    }

    func testDiskRatesDoNotAttributeTwoSamplingIntervalsToOne() {
        var previous: DiskProbe.DiskCounters? = DiskProbe.DiskCounters(readBytes: 100, writeBytes: 200)
        let process = ProcessSample(pid: 7, name: "Sample", diskReadPerSecond: 12, diskWritePerSecond: 3)
        let fallback = MonitoringEngine.diskReading(counters: nil, previous: &previous, processes: [process], interval: 1)
        XCTAssertEqual(fallback.readBytesPerSecond, 12)
        XCTAssertNil(fallback.totalReadBytes)
        let recovery = MonitoringEngine.diskReading(
            counters: .init(readBytes: 500, writeBytes: 600), previous: &previous, processes: [], interval: 1)
        XCTAssertEqual(recovery.readBytesPerSecond, 0)
        XCTAssertEqual(recovery.writeBytesPerSecond, 0)
        XCTAssertEqual(recovery.totalReadBytes, 500)
        let next = MonitoringEngine.diskReading(
            counters: .init(readBytes: 550, writeBytes: 630), previous: &previous, processes: [], interval: 2)
        XCTAssertEqual(next.readBytesPerSecond, 25)
        XCTAssertEqual(next.writeBytesPerSecond, 15)
    }

    func testTighteningRetentionImmediatelyPrunesRawAndHourlyData() async throws {
        let store = try MetricsHistoryStore(databaseURL: URL(fileURLWithPath: ":memory:"))
        let now = Date(timeIntervalSince1970: 10_000_000)
        let old = now.addingTimeInterval(-10 * 86_400)
        await store.record(SystemSnapshot(timestamp: old))
        await store.record(SystemSnapshot(timestamp: now))
        await store.pruneIfExpired(retentionDays: 365, now: now)
        let before = await store.series(metric: .cpu, from: .distantPast, to: now)
        XCTAssertEqual(before.count, 2)
        XCTAssertNotNil(before.first?.peak)
        await store.pruneIfExpired(retentionDays: 7, now: now.addingTimeInterval(1))
        let after = await store.series(metric: .cpu, from: .distantPast, to: now)
        XCTAssertEqual(after.map(\.timestamp), [now])
    }

    private actor Recorder: AlertEngine.AlertNotifier {
        var kinds: [AlertEngine.Finding.Kind] = []
        func raise(_ finding: AlertEngine.Finding) async { kinds.append(finding.kind) }
    }

    private func thresholds(enabled: Bool = true) -> AlertEngine.AlertThresholds {
        .init(isEnabled: enabled, cpuPercent: 50, cpuWindowMinutes: 1, memoryGrowthBytes: 10_000,
              diskBytesPerSecond: 1_000_000, networkBytesPerSecond: 1_000_000)
    }

    private func snapshot(_ seconds: Double, cpu: Double = 90, memory: Int64 = 1) -> SystemSnapshot {
        let process = ProcessSample(pid: 42, name: "Fixture", residentBytes: memory, cpuPercent: cpu)
        let group = AppProcessGroup(id: "app:test", name: "Fixture", kind: .app, bundlePath: nil, bundleID: "test", members: [process])
        return SystemSnapshot(timestamp: Date(timeIntervalSince1970: seconds), groups: [group])
    }

    func testReturningGroupDoesNotInheritCPUWindowAcrossEmptySnapshot() async {
        let recorder = Recorder()
        let engine = AlertEngine(settings: thresholds(), notifier: recorder)
        await engine.evaluate(snapshot(100))
        await engine.evaluate(SystemSnapshot(timestamp: Date(timeIntervalSince1970: 115)))
        await engine.evaluate(snapshot(131))
        let afterReturn = await recorder.kinds
        XCTAssertTrue(afterReturn.isEmpty)
        await engine.evaluate(snapshot(162))
        let afterSustained = await recorder.kinds
        XCTAssertEqual(afterSustained, [.cpu])
    }

    func testDisablingAlertsDiscardsPreDisableObservations() async {
        let recorder = Recorder()
        let engine = AlertEngine(settings: thresholds(), notifier: recorder)
        await engine.evaluate(snapshot(100))
        await engine.updateThresholds(thresholds(enabled: false))
        await engine.updateThresholds(thresholds())
        await engine.evaluate(snapshot(131))
        let findings = await recorder.kinds
        XCTAssertTrue(findings.isEmpty)
    }

    func testExpiredMemoryBaselineDoesNotFireAfterSleep() async {
        let recorder = Recorder()
        let engine = AlertEngine(settings: thresholds(), notifier: recorder)
        await engine.evaluate(snapshot(100, cpu: 0))
        await engine.evaluate(snapshot(8000, cpu: 0, memory: 20_000))
        let afterWake = await recorder.kinds
        XCTAssertTrue(afterWake.isEmpty)
        await engine.evaluate(snapshot(11_600, cpu: 0, memory: 40_000))
        let afterHour = await recorder.kinds
        XCTAssertEqual(afterHour, [.memory])
    }
}
