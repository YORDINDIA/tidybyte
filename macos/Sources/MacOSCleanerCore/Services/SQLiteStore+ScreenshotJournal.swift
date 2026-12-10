import Darwin
import Foundation

/// Persisted separately from history: an intent is not proof that a move succeeded.
struct ScreenshotMoveIntent: Codable, Sendable {
    var token = UUID()
    var owner = getpid()
    var ownerStart = SQLiteStore.processStartTime(of: getpid())

    var ownerHasExited: Bool {
        guard owner > 0 else { return false }
        if kill(owner, 0) != 0 { return errno == ESRCH }
        guard let ownerStart, let current = SQLiteStore.processStartTime(of: owner) else { return false }
        return ownerStart != current
    }

    let from: URL
    let parent: FileArtifactIdentity
    let birth: ScreenshotFileBirth
    let restoredCreation: Date?
    let previous: ScreenshotRenameRecord?
    let result: ScreenshotRenameRecord
    let example: StyleLearningExample?

    enum Position { case source, destination, unchanged }

    func position() throws -> Position {
        let to = result.currentURL
        let folder = from.deletingLastPathComponent()
        guard folder == to.deletingLastPathComponent(),
              FileArtifactIdentity.capture(at: folder) == parent,
              let device = result.deviceID, let inode = result.inodeID else {
            throw ScreenshotRenameError.identityMismatch(from)
        }
        let wanted = FileArtifactIdentity(deviceID: device, inodeID: inode)
        // On insensitive volumes an inode lookup also succeeds for a third spelling.
        // No position is accepted without the corresponding byte-exact entry.
        let names = try FileManager.default.contentsOfDirectory(atPath: folder.path)
        let hasFrom = names.contains { $0.utf8.elementsEqual(from.lastPathComponent.utf8) }
        let hasTo = names.contains { $0.utf8.elementsEqual(to.lastPathComponent.utf8) }
        let sameName = from.path.utf8.elementsEqual(to.path.utf8)
        let atDestination = hasTo && !hasFrom
        let source = try identity(at: from, allowRestoredBirth: atDestination)
        let target = try identity(at: to, allowRestoredBirth: atDestination)
        if sameName, source == wanted, hasFrom { return .unchanged }
        if hasFrom != hasTo {
            if hasFrom, source == wanted, target == nil || target == wanted { return .source }
            if hasTo, target == wanted, source == nil || source == wanted { return .destination }
        }
        throw ScreenshotRenameError.identityMismatch(from)
    }

    static func overrideMetadata(record: ScreenshotRenameRecord, newURL: URL)
        -> (record: ScreenshotRenameRecord, example: StyleLearningExample) {
        let suggestedStem = URL(fileURLWithPath: record.newFileName).deletingPathExtension().lastPathComponent
        let userStem = newURL.deletingPathExtension().lastPathComponent
        let keywords = (record.ocrSnippet ?? "")
            .split(whereSeparator: \.isWhitespace)
            .prefix(8)
            .map(String.init)

        let example = StyleLearningAnalyzer.analyzeOverride(
            suggestedTitle: suggestedStem,
            userChosenTitle: userStem,
            ocrKeywords: keywords
        )

        var updated = record
        updated.status = .userOverridden
        updated.currentURL = newURL.standardizedFileURL
        updated.newFileName = newURL.lastPathComponent
        return (updated, example)
    }

    private func identity(at url: URL, allowRestoredBirth: Bool) throws -> FileArtifactIdentity? {
        var info = stat()
        if lstat(url.path, &info) == 0 {
            let observed = ScreenshotFileBirth(info)
            // setAttributes may quantize a restored creation Date to filesystem precision.
            let restored = allowRestoredBirth
                && restoredCreation.map { abs($0.timeIntervalSince1970 - observed.secondsSinceEpoch) < 0.000001 } == true
            guard observed == birth || restored else { throw ScreenshotRenameError.identityMismatch(url) }
            return FileArtifactIdentity(deviceID: UInt64(info.st_dev), inodeID: info.st_ino)
        }
        if errno == ENOENT { return nil }
        throw ScreenshotRenameError.identityMismatch(url)
    }
}

struct ScreenshotFileBirth: Codable, Equatable, Sendable {
    let seconds: Int
    let nanos: Int

    init(_ info: stat) {
        seconds = info.st_birthtimespec.tv_sec
        nanos = info.st_birthtimespec.tv_nsec
    }

    static func capture(at url: URL) throws -> Self {
        var info = stat()
        guard lstat(url.path, &info) == 0 else { throw ScreenshotRenameError.identityMismatch(url) }
        return Self(info)
    }

    var secondsSinceEpoch: Double { Double(seconds) + Double(nanos) / 1_000_000_000 }
}

extension SQLiteStore {
    /// Called inside deleteAllData's IMMEDIATE transaction.
    func screenshotSafeResetTables() throws -> ReversedCollection<[SQLiteTable]> {
        try reconcileScreenshotMove()
        return SQLiteTable.allCases.reversed()
    }

    private static let screenshotIntentKey = "screenshot:pending-move"

    func prepareScreenshotMove(_ intent: ScreenshotMoveIntent) throws {
        try requireMutationHistory()
        try withTransaction {
            try reconcileScreenshotMove()
            try validateScreenshotPrevious(intent.previous, id: intent.result.id)
            guard try intent.position() != .destination else { throw ScreenshotRenameError.identityMismatch(intent.from) }
            try saveCleanupState(intent, key: Self.screenshotIntentKey)
        }
    }

    /// No suspension while holding the SQLite write lock. A second connection can
    /// reconcile between prepare and execute, but the owner must recheck its token.
    func executeScreenshotMove(_ intent: ScreenshotMoveIntent, move: @Sendable () throws -> Void) throws {
        try withTransaction {
            let pending = try loadCleanupState(ScreenshotMoveIntent.self, key: Self.screenshotIntentKey)
            guard pending?.token == intent.token else { throw ScreenshotRenameError.identityMismatch(intent.from) }
            try validateScreenshotPrevious(intent.previous, id: intent.result.id)
            switch try intent.position() {
            case .source: try move()
            case .unchanged: break
            case .destination: throw ScreenshotRenameError.identityMismatch(intent.from)
            }
            guard try intent.position() != .source else { throw ScreenshotRenameError.identityMismatch(intent.from) }
            try finalizeScreenshotMove(intent)
        }
    }

    /// Metadata-only reconciliation; never replay a move, change timestamps or remove a file.
    func reconcileScreenshotMove(cancelUnstarted: Bool = true, failedToken: UUID? = nil) throws {
        // Ordinary history reads do not contend for a writer lock on healthy stores.
        guard try loadCleanupState(ScreenshotMoveIntent.self, key: Self.screenshotIntentKey) != nil else { return }
        try withTransaction {
            guard let intent = try loadCleanupState(ScreenshotMoveIntent.self, key: Self.screenshotIntentKey) else { return }
            try validateScreenshotPrevious(intent.previous, id: intent.result.id)
            switch try intent.position() {
            case .source, .unchanged:
                if cancelUnstarted {
                    guard intent.ownerHasExited || intent.token == failedToken else { throw POSIXError(.EBUSY) }
                    try deleteScreenshotIntent()
                }
            case .destination: try finalizeScreenshotMove(intent)
            }
        }
    }

    func validateScreenshotPrevious(_ previous: ScreenshotRenameRecord?, id: String) throws {
        let stored = try selectJSON("SELECT json FROM \(SQLiteTable.screenshotRenames.rawValue) WHERE id = ?",
                                    values: [.text(id)], as: ScreenshotRenameRecord.self).first
        // Stored history uses second-precision ISO dates; callers may still hold
        // the original record with subsecond timestamps.
        let normalizer = JSONEncoder()
        normalizer.dateEncodingStrategy = .iso8601
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        let normalized = try previous.map { try decoder.decode(ScreenshotRenameRecord.self, from: normalizer.encode($0)) }
        guard stored == normalized else { throw ScreenshotRenameError.alreadyReverted }
    }

    func recordScreenshotOverride(
        _ record: ScreenshotRenameRecord, previous: ScreenshotRenameRecord, example: StyleLearningExample
    ) throws {
        try withTransaction {
            try reconcileScreenshotMove()
            try validateScreenshotPrevious(previous, id: record.id)
            try saveScreenshotRename(record)
            try saveStyleExample(example)
        }
    }

    private func finalizeScreenshotMove(_ intent: ScreenshotMoveIntent) throws {
        try saveScreenshotRename(intent.result)
        if let example = intent.example { try saveStyleExample(example) }
        try deleteScreenshotIntent()
    }

    private func deleteScreenshotIntent() throws {
        try execute("DELETE FROM \(SQLiteTable.cleanupState.rawValue) WHERE id = ?", values: [.text(Self.screenshotIntentKey)])
    }
}
