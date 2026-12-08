import Foundation
import Observation
import UIKit

/// Watches what the device can take (heat, Low Power Mode, memory warnings) and
/// slows or stops library scans to match. Every scan calls `throttle()` between
/// photos through `ScanRunner.pace()`.
///
/// A scan that ignores these gets killed by iOS, or makes the phone too hot to
/// hold, which is what users of large libraries reported.
@Observable
@MainActor
final class ScanGovernor {
    static let shared = ScanGovernor()

    private(set) var level: ScanPacing.Level = .normal

    @ObservationIgnored private let processInfo: ProcessInfo
    @ObservationIgnored private var memoryPressureUntil: ContinuousClock.Instant?
    @ObservationIgnored private var memoryTimer: Task<Void, Never>?
    @ObservationIgnored private var observers: [NSObjectProtocol] = []

    init(processInfo: ProcessInfo = .processInfo, center: NotificationCenter = .default) {
        self.processInfo = processInfo
        let names: [Notification.Name] = [
            ProcessInfo.thermalStateDidChangeNotification,
            .NSProcessInfoPowerStateDidChange,
        ]
        for name in names {
            observers.append(center.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor in self?.refresh() }
            })
        }
        observers.append(center.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in self?.memoryWarningReceived() }
        })
        refresh()
    }

    nonisolated static func heat(_ state: ProcessInfo.ThermalState) -> ScanPacing.Heat {
        switch state {
        case .nominal: .nominal
        case .fair: .fair
        case .serious: .serious
        case .critical: .critical
        @unknown default: .serious
        }
    }

    /// iOS warned that memory is short: scans slow down for a while.
    func memoryWarningReceived() {
        memoryPressureUntil = .now + ScanPacing.memoryPressureWindow
        refresh()
        memoryTimer?.cancel()
        memoryTimer = Task { [weak self] in
            try? await Task.sleep(for: ScanPacing.memoryPressureWindow)
            guard !Task.isCancelled else { return }
            self?.refresh()
        }
    }

    func refresh() {
        let underPressure = memoryPressureUntil.map { $0 > .now } ?? false
        let next = ScanPacing.level(
            thermal: Self.heat(processInfo.thermalState),
            lowPowerMode: processInfo.isLowPowerModeEnabled,
            memoryPressure: underPressure
        )
        if next != level { level = next }
    }

    /// Returns at once at full speed, after the level's delay when slowed, and
    /// only when the device recovers (or the task is cancelled) when halted.
    func throttle() async {
        refresh()
        while !Task.isCancelled {
            switch level {
            case .normal:
                return
            case let .slowed(_, delay):
                try? await Task.sleep(for: delay)
                return
            case .halted:
                try? await Task.sleep(for: .seconds(2))
                refresh()
            }
        }
    }
}
