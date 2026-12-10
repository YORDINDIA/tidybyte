import Foundation

/// The targets reviewed by the user, with their identities captured before confirmation.
public struct ShredderSelection: Identifiable, Sendable {
    public struct Target: Identifiable, Sendable {
        public let id: Int
        public let url: URL
        public let isDirectory: Bool?
        fileprivate let identity: FileIdentity?
    }

    public static var confirmationTitle: String { L10n.string("Permanent filesystem removal") }

    public let id = UUID()
    public let targets: [Target]
}

public struct ShredderOutcome: Identifiable, Equatable, Sendable {
    public enum Status: Equatable, Sendable {
        case removed
        case refused
        case unavailable
        case changed
        case failed
        case folderRemovalIncomplete

        public var localizedLabel: String {
            switch self {
            case .removed: L10n.string("1 item permanently removed.")
            case .refused: L10n.string("Protected")
            case .unavailable, .changed: L10n.string("This item is not available for changes.")
            case .failed: L10n.string("Failed")
            case .folderRemovalIncomplete: L10n.string("Folder removal did not complete; some contents may already have been removed.")
            }
        }
    }

    public let id: Int
    public let url: URL
    public let status: Status
}

enum ShredderRemoval {
    static func prepare(urls: [URL], fileManager: FileManager) -> ShredderSelection {
        let targets = urls.enumerated().map { index, url in
            let identity = url.isFileURL ? try? ReviewSafety.identity(at: url) : nil
            let isDirectory = identity == nil ? nil : directoryStatus(at: url, fileManager: fileManager)
            return ShredderSelection.Target(id: index, url: url, isDirectory: isDirectory, identity: identity)
        }
        return ShredderSelection(targets: targets)
    }

    static func remove(selection: ShredderSelection, fileManager: FileManager) -> [ShredderOutcome] {
        let policy = PathSafetyPolicy()
        return selection.targets.map { target in
            ShredderOutcome(id: target.id, url: target.url, status: remove(target, policy: policy, fileManager: fileManager))
        }
    }

    private static func remove(
        _ target: ShredderSelection.Target,
        policy: PathSafetyPolicy,
        fileManager: FileManager
    ) -> ShredderOutcome.Status {
        let url = target.url
        guard url.isFileURL,
              let expected = target.identity,
              let wasDirectory = target.isDirectory,
              let current = try? ReviewSafety.identity(at: url),
              let isDirectory = directoryStatus(at: url, fileManager: fileManager) else { return .unavailable }
        guard current == expected, isDirectory == wasDirectory else { return .changed }
        // Re-audit folders at execution, including protected descendants. Do not
        // substitute a different filesystem object if the selected path changes.
        guard policy.decide(target: url, isDirectory: isDirectory, descendants: isDirectory) == .allow else {
            return .refused
        }
        guard (try? ReviewSafety.identity(at: url)) == expected else { return .changed }
        do {
            // This is unlink/removal, not forensic erasure, and bypasses Trash.
            try fileManager.removeItem(at: url)
            return .removed
        } catch {
            return isDirectory ? .folderRemovalIncomplete : .failed
        }
    }

    private static func directoryStatus(at url: URL, fileManager: FileManager) -> Bool? {
        guard let attributes = try? fileManager.attributesOfItem(atPath: url.path),
              let type = attributes[.type] as? FileAttributeType else { return nil }
        return type == .typeDirectory
    }
}
