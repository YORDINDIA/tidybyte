import Foundation

/// Reads the storage device health reported by Disk Utility.
public enum DiskHealthProbe {
    public enum Status: String, Sendable, Equatable {
        case healthy
        case failing
        case unavailable

        public var title: String {
            switch self {
            case .healthy: String(localized: "Disk health: Healthy")
            case .failing: String(localized: "Disk health: Failing")
            case .unavailable: String(localized: "Disk health unavailable")
            }
        }

        public var icon: String {
            switch self {
            case .healthy: "checkmark.circle.fill"
            case .failing: "xmark.octagon.fill"
            case .unavailable: "questionmark.circle"
            }
        }
    }

    public static func current() async -> Status {
        let result = await ProcessRunner.run(
            URL(fileURLWithPath: "/usr/sbin/diskutil"),
            arguments: ["info", "-plist", "/"],
            timeout: 5
        )
        guard result.exitCode == 0, let data = result.stdout.data(using: .utf8) else {
            return .unavailable
        }
        return parse(plistData: data)
    }

    public static func parse(plistData: Data) -> Status {
        guard let properties = try? PropertyListSerialization.propertyList(from: plistData, options: [], format: nil),
              let dictionary = properties as? [String: Any],
              let value = dictionary["SMARTStatus"] as? String else {
            return .unavailable
        }
        return switch value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
        case "verified", "healthy", "ok": .healthy
        case "failing", "failed", "failure": .failing
        default: .unavailable
        }
    }
}
