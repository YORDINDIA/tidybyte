import Foundation

/// How hard a scan may work right now. Pure, so the rule is testable.
///
/// A scan of a large library keeps the CPU busy for minutes. When the device is
/// hot, low on battery or short of memory, it slows down; when it is about to be
/// throttled by the system, it waits.
enum ScanPacing {
    /// `ProcessInfo.ThermalState`, without the platform dependency.
    enum Heat: Equatable, Sendable {
        case nominal, fair, serious, critical
    }

    enum Reason: Equatable, Sendable {
        case thermal
        case lowPower
        case memory
    }

    enum Level: Equatable, Sendable {
        /// Full speed.
        case normal
        /// A pause after each unit of work, so the duty cycle drops.
        case slowed(Reason, delay: Duration)
        /// No work until the reason clears.
        case halted(Reason)

        var reason: Reason? {
            switch self {
            case .normal: nil
            case let .slowed(reason, _), let .halted(reason): reason
            }
        }
    }

    /// The pause after each photo while the device is hot, serious thermal state.
    static let thermalDelay: Duration = .milliseconds(250)
    /// While iOS has just warned about memory, giving it time to recover.
    static let memoryDelay: Duration = .milliseconds(150)
    /// In Low Power Mode: about a quarter less heat and battery per photo.
    static let lowPowerDelay: Duration = .milliseconds(80)
    /// How long after a memory warning a scan stays slowed.
    static let memoryPressureWindow: Duration = .seconds(30)

    /// The most severe reason wins: heat before memory before battery.
    static func level(thermal: Heat, lowPowerMode: Bool, memoryPressure: Bool) -> Level {
        if thermal == .critical { return .halted(.thermal) }
        if thermal == .serious { return .slowed(.thermal, delay: thermalDelay) }
        if memoryPressure { return .slowed(.memory, delay: memoryDelay) }
        if lowPowerMode { return .slowed(.lowPower, delay: lowPowerDelay) }
        return .normal
    }
}
