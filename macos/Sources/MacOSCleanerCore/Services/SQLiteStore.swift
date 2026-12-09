import Foundation
import os
import SQLite3

private let sqliteTransient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

public enum DatabaseError: Error, LocalizedError, Sendable {
    case openFailed(String)
    case migrationFailed(String)
    case prepareFailed(String)
    case bindFailed(String)
    case stepFailed(String)
    case encodingFailed(String)
    case decodingFailed(String)
    case databaseUnavailable
    case durableHistoryUnavailable
    case checkpointFailed(String)
    case exportFailed(String)

    public var errorDescription: String? {
        switch self {
        case .openFailed(let message): message
        case .migrationFailed(let message): message
        case .prepareFailed(let message): message
        case .bindFailed(let message): message
        case .stepFailed(let message): message
        case .encodingFailed(let message): message
        case .decodingFailed(let message): message
        case .databaseUnavailable: String(localized: "SQLite database is unavailable.", comment: "Error when SQLite database is unavailable")
        case .durableHistoryUnavailable:
            String(
                localized: """
                    Temporary storage cannot keep recovery history. No changes were applied. \
                    Free disk space or check Application Support permissions, then reopen Tidybyte.
                    """,
                comment: "Blocked file and photo change when only temporary history is available"
            )
        case .checkpointFailed(let message): message
        case .exportFailed(let message): message
        }
    }
}

public enum SQLiteTable: String, CaseIterable, Sendable {
    case scanSessions = "scan_sessions"
    case volumes
    case fileRecords = "file_records"
    case fingerprints
    case contentSummaries = "content_summaries"
    case projects
    case relationshipEdges = "relationship_edges"
    case findings
    case recommendations
    case plans
    case plannedActions = "planned_actions"
    case operationLogs = "operation_logs"
    case undoRecords = "undo_records"
    case memoryRules = "memory_rules"
    case regretEvents = "regret_events"
    case storageSnapshots = "storage_snapshots"
    case fileHashes = "file_hashes"
    case cleanupState = "cleanup_state"
    case cleanupActivity = "cleanup_activity"
    case cleanupSnapshots = "cleanup_snapshots"
    case screenshotRenames = "screenshot_renames"
    case screenshotStyleExamples = "screenshot_style_examples"
}

/// Persistent content-hash cache entry. Keyed by normalized path; a cached
/// hash is valid only when size and mtime both match, so edits invalidate it.
public struct FileHashCacheEntry: Codable, Sendable {
    public var path: String
    public var sizeBytes: Int64
    public var modifiedAt: Date?
    public var fullHash: String
    /// Inode and status-change time when the hash was taken. A replaced file or a
    /// rewrite that restores mtime still changes these, so the cached hash is not reused.
    public var inode: UInt64?
    /// Status-change time in nanoseconds since the epoch. An integer keeps the full
    /// precision of the file system's timestamp, so equality is exact.
    public var changedAtNanoseconds: Int64?

    public init(
        path: String, sizeBytes: Int64, modifiedAt: Date?, fullHash: String,
        inode: UInt64? = nil, changedAtNanoseconds: Int64? = nil
    ) {
        self.path = path
        self.sizeBytes = sizeBytes
        self.modifiedAt = modifiedAt
        self.fullHash = fullHash
        self.inode = inode
        self.changedAtNanoseconds = changedAtNanoseconds
    }

    /// True when this cached hash still describes the file at `(sizeBytes, modifiedAt, inode, changedAtNanoseconds)`.
    public func matches(
        sizeBytes: Int64,
        modifiedAt: Date?,
        inode: UInt64? = nil,
        changedAtNanoseconds: Int64? = nil
    ) -> Bool {
        guard self.sizeBytes == sizeBytes else { return false }
        if let inode, self.inode != inode { return false }
        if let changedAtNanoseconds, self.changedAtNanoseconds != changedAtNanoseconds { return false }
        switch (self.modifiedAt, modifiedAt) {
        case (nil, nil):
            return true
        case let (expected?, actual?):
            return abs(actual.timeIntervalSince(expected)) <= 1
        default:
            return false
        }
    }
}

enum SQLiteValue {
    case text(String)
    case integer(Int64)
    case real(Double)
    case null
}

public actor SQLiteStore {
    private static let logger = Logger(subsystem: AppIdentity.bundleIdentifier, category: "SQLiteStore")
    private let databaseURL: URL
    /// Temporary fallback can still scan and keep session-local state, but must
    /// never be the sole history for a filesystem or PhotoKit mutation.
    nonisolated public let allowsFileMutations: Bool

    nonisolated public func requireMutationHistory() throws {
        guard allowsFileMutations else { throw DatabaseError.durableHistoryUnavailable }
    }
    // SAFETY: `database` is an unsafe pointer that cannot conform to Sendable.
    // Actor isolation protects all public methods. SQLITE_OPEN_FULLMUTEX ensures
    // the SQLite connection itself is thread-safe. The `nonisolated(unsafe)` is
    // required only for deinit access via withExtendedLifetime.
    private nonisolated(unsafe) var database: OpaquePointer?
    private let encoder: JSONEncoder
    private let decoder: JSONDecoder
    // SAFETY: `isClosed` is accessed from the nonisolated deinit to avoid double-close.
    // Only mutated under actor isolation (via close()). deinit reads it after
    // withExtendedLifetime ensures the object stays alive, so no data race occurs.
    private nonisolated(unsafe) var isClosed = false
    private let isUnavailable: Bool
    // Tracks whether an explicit transaction is open on this connection so nested
    // bulk-write paths (e.g. savePlan calling saveAll) skip BEGIN/COMMIT and reuse
    // the outer transaction. Only mutated under actor isolation.
    private var isInTransaction = false

    public init(databaseURL: URL? = nil, allowsFileMutations: Bool = true) throws {
        let resolvedURL = try databaseURL ?? Self.defaultDatabaseURL()
        self.databaseURL = resolvedURL
        self.encoder = JSONEncoder()
        self.decoder = JSONDecoder()
        self.isUnavailable = false
        self.allowsFileMutations = allowsFileMutations
        encoder.dateEncodingStrategy = .iso8601
        decoder.dateDecodingStrategy = .iso8601

        // SQLite recognizes the literal string ":memory:" as a special in-memory database
        // identifier. However, `URL(fileURLWithPath: ":memory:").path` resolves to an
        // absolute filesystem path (e.g. "/Users/.../:memory:"), which SQLite treats as a
        // regular file — creating a large on-disk file instead of an in-memory DB. Detect
        // this case and pass the raw ":memory:" string to sqlite3_open_v2.
        let openPath: String
        if resolvedURL.lastPathComponent == ":memory:" {
            openPath = ":memory:"
        } else {
            openPath = resolvedURL.path
        }

        var handle: OpaquePointer?
        let openResult = sqlite3_open_v2(
            openPath,
            &handle,
            SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE | SQLITE_OPEN_FULLMUTEX,
            nil
        )
        guard openResult == SQLITE_OK, let handle else {
            let message = handle.flatMap { sqlite3_errmsg($0) }.map { String(cString: $0) } ?? String(localized: "Unable to open SQLite database.", comment: "Fallback error when SQLite open fails with no message")
            if let handle {
                sqlite3_close(handle)
            }
            throw DatabaseError.openFailed(message)
        }
        self.database = handle
        try Self.migrate(database: handle)
    }

    deinit {
        withExtendedLifetime(self) {
            guard !isUnavailable, let db = unsafeDatabasePointer() else { return }
            sqlite3_close(db)
        }
    }

    /// Returns the raw database pointer for use in nonisolated contexts (e.g., deinit).
    /// This is intentionally nonisolated to allow safe cleanup during deallocation.
    private nonisolated func unsafeDatabasePointer() -> OpaquePointer? {
        database
    }

    public func close() {
        guard !isClosed, !isUnavailable, let database else { return }
        sqlite3_close(database)
        self.database = nil
        isClosed = true
    }

    public func saveCleanupState<T: Encodable & Sendable>(_ value: T, key: String) throws {
        try upsert(JSONEncoder().encode(value), id: key, table: .cleanupState)
    }

    public func loadCleanupState<T: Decodable & Sendable>(_ type: T.Type, key: String) throws -> T? {
        guard let data = try selectJSON("SELECT json FROM cleanup_state WHERE id = ?",
                                        values: [.text(key)], as: Data.self).first else { return nil }
        return try JSONDecoder().decode(type, from: data)
    }

    public func resetReviewHistory() throws {
        try execute("DELETE FROM cleanup_state WHERE id LIKE 'review:%' OR id = 'draft'", values: [])
    }

    public func saveActivity(_ event: ActivityEvent) throws {
        try upsert(JSONEncoder().encode(event), id: event.id, table: .cleanupActivity)
    }

    public func cleanupActivity() throws -> [ActivityEvent] {
        try selectJSON("SELECT json FROM cleanup_activity ORDER BY created_at DESC", values: [], as: Data.self)
            .map { try JSONDecoder().decode(ActivityEvent.self, from: $0) }
    }

    public func cleanupActivity(id: String) throws -> ActivityEvent? {
        guard let data = try selectJSON(
            "SELECT json FROM cleanup_activity WHERE id = ?", values: [.text(id)], as: Data.self).first else {
            return nil
        }
        return try JSONDecoder().decode(ActivityEvent.self, from: data)
    }

    public func saveCleanupSnapshot(_ snapshot: CleanupSnapshot) throws {
        try upsert(JSONEncoder().encode(snapshot), id: snapshot.id, table: .cleanupSnapshots)
    }

    public func cleanupSnapshots(scopeID: String) throws -> [CleanupSnapshot] {
        try selectJSON("SELECT json FROM cleanup_snapshots ORDER BY created_at", values: [], as: Data.self)
            .map { try JSONDecoder().decode(CleanupSnapshot.self, from: $0) }
            .filter { $0.scopeID == scopeID }
    }

    /// Returns the file URL of the SQLite database.
    public func databaseFileURL() -> URL {
        databaseURL
    }

    /// Runs a TRUNCATE WAL checkpoint so all committed writes are folded into the
    /// main database file, making it safe to copy with FileManager. Uses the
    /// sqlite3 C API directly; no SQL strings are built.
    public func checkpointWAL() throws {
        guard !isUnavailable, let database else {
            throw DatabaseError.databaseUnavailable
        }
        let result = sqlite3_wal_checkpoint_v2(database, nil, SQLITE_CHECKPOINT_TRUNCATE, nil, nil)
        // SQLITE_BUSY means another connection holds the WAL, so the checkpoint
        // could not complete. exportCopy(to:) still produces a consistent snapshot
        // via the backup API in that case; only hard failures throw here.
        guard result == SQLITE_OK || result == SQLITE_BUSY else {
            throw DatabaseError.checkpointFailed(lastErrorMessage())
        }
    }

    /// Exports a consistent snapshot of the database to `destination` using the
    /// SQLite backup API (sqlite3_backup_init/step/finish). The backup reads the
    /// committed state across the main file and the WAL, so the copy is complete
    /// even without a preceding checkpoint. Creates the destination directory if
    /// needed and replaces any existing file at `destination`.
    public func exportCopy(to destination: URL) throws {
        guard !isUnavailable, let source = database else {
            throw DatabaseError.databaseUnavailable
        }
        // Fold WAL content into the main file first so the destination is also a
        // complete standalone database if it is later copied with FileManager.
        try checkpointWAL()

        // Never export over the live database or its WAL and shared-memory files.
        let livePath = databaseURL.resolvingSymlinksInPath().path
        let targetPath = destination.resolvingSymlinksInPath().path
        guard targetPath != livePath, !targetPath.hasPrefix(livePath + "-") else {
            let message = String(
                localized: "Choose a different file. The export would overwrite the live database.",
                comment: "Error when the export destination is the live database")
            throw DatabaseError.exportFailed(message)
        }

        try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
        // Back up to a sibling file first. The existing export is replaced only after the backup is complete.
        let staging = destination.deletingLastPathComponent()
            .appendingPathComponent(".\(destination.lastPathComponent).\(UUID().uuidString).partial")
        defer { try? FileManager.default.removeItem(at: staging) }

        var destinationHandle: OpaquePointer?
        let openResult = sqlite3_open_v2(staging.path, &destinationHandle, SQLITE_OPEN_CREATE | SQLITE_OPEN_READWRITE, nil)
        guard openResult == SQLITE_OK, let destinationHandle else {
            let message = destinationHandle.flatMap { sqlite3_errmsg($0) }.map { String(cString: $0) }
                ?? String(localized: "Unable to open export destination.", comment: "Error when opening the export destination database")
            if let destinationHandle { sqlite3_close(destinationHandle) }
            throw DatabaseError.exportFailed(message)
        }
        do {
            try Self.runSQLiteBackup(from: source, to: destinationHandle)
            sqlite3_close(destinationHandle)
        } catch {
            sqlite3_close(destinationHandle)
            throw error
        }
        try Self.promoteExportedDatabase(from: staging, to: destination)
    }

    private static func runSQLiteBackup(from source: OpaquePointer, to destination: OpaquePointer) throws {
        guard let backup = sqlite3_backup_init(destination, "main", source, "main") else {
            throw DatabaseError.exportFailed(String(cString: sqlite3_errmsg(destination)))
        }
        var stepResult = sqlite3_backup_step(backup, -1)
        var busyRetries = 0
        while stepResult == SQLITE_BUSY || stepResult == SQLITE_LOCKED {
            busyRetries += 1
            if busyRetries > 500 { break }
            sqlite3_sleep(10)
            stepResult = sqlite3_backup_step(backup, -1)
        }
        guard stepResult == SQLITE_DONE else {
            _ = sqlite3_backup_finish(backup)
            throw DatabaseError.exportFailed(
                String(localized: "Database export failed with code \(stepResult).", comment: "Error when a database backup step fails")
            )
        }
        guard sqlite3_backup_finish(backup) == SQLITE_OK else {
            throw DatabaseError.exportFailed(
                String(localized: "Database export could not be finalized.", comment: "Error when finalizing a database backup")
            )
        }
    }

    private static func promoteExportedDatabase(from staging: URL, to destination: URL) throws {
        if FileManager.default.fileExists(atPath: destination.path) {
            _ = try FileManager.default.replaceItemAt(destination, withItemAt: staging)
            for sidecar in ["-wal", "-shm"] {
                let sidecarURL = URL(fileURLWithPath: destination.path + sidecar)
                if FileManager.default.fileExists(atPath: sidecarURL.path) {
                    try? FileManager.default.removeItem(at: sidecarURL)
                }
            }
        } else {
            try FileManager.default.moveItem(at: staging, to: destination)
        }
    }

    public static func inMemory(allowsFileMutations: Bool = true) throws -> SQLiteStore {
        try SQLiteStore(databaseURL: URL(fileURLWithPath: ":memory:"), allowsFileMutations: allowsFileMutations)
    }

    public static var unavailable: SQLiteStore {
        let store = SQLiteStore(
            databaseURL: URL(fileURLWithPath: "/dev/null"),
            encoder: JSONEncoder(),
            decoder: JSONDecoder(),
            database: nil,
            isUnavailable: true
        )
        return store
    }

    private init(databaseURL: URL, encoder: JSONEncoder, decoder: JSONDecoder, database: OpaquePointer?, isUnavailable: Bool) {
        self.databaseURL = databaseURL
        self.encoder = encoder
        self.decoder = decoder
        self.database = database
        self.isUnavailable = isUnavailable
        self.allowsFileMutations = false
    }

    public nonisolated static func defaultDatabaseURL() throws -> URL {
        guard let baseURL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            throw DatabaseError.databaseUnavailable
        }
        let directory = baseURL.appendingPathComponent(AppIdentity.supportFolderName, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        return directory.appendingPathComponent(AppIdentity.databaseFileName, isDirectory: false)
    }

    public func deleteAllData() throws {
        try withTransaction {
            for table in SQLiteTable.allCases.reversed() {
                try execute("DELETE FROM \(table.rawValue)", values: [])
            }
        }
    }

    /// Test seam: session rows written with these statuses fail, so the status-write
    /// fallbacks in ScanOrchestrator can be exercised. Empty in production.
    var failingSessionStatuses: Set<ScanSessionStatus> = []

    func setFailingSessionStatuses(_ statuses: Set<ScanSessionStatus>) {
        failingSessionStatuses = statuses
    }

    public func saveScanSession(_ session: ScanSession) throws {
        if failingSessionStatuses.contains(session.status) {
            throw DatabaseError.stepFailed("injected fault for status \(session.status.rawValue)")
        }
        try upsert(session, id: session.id, table: .scanSessions)
    }

    public func saveVolume(_ volume: Volume) throws {
        try upsert(volume, id: volume.id, table: .volumes)
    }

    public func saveFileRecords(_ records: [FileRecord]) throws {
        try saveAll(records, idKeyPath: \.id, table: .fileRecords)
    }

    /// Types whose models carry no session field (fingerprints, content
    /// summaries, projects, relationship edges, recommendations) must be
    /// stamped with `scanSessionID` here, or the restore loaders — which all
    /// filter `WHERE scan_session_id = ?` — can never find them.
    public func saveFingerprints(_ fingerprints: [FileFingerprint], scanSessionID: String) throws {
        try saveAll(fingerprints, idKeyPath: \.fileID, table: .fingerprints, scanSessionID: scanSessionID)
    }

    public func saveContentSummaries(_ summaries: [ContentSummary], scanSessionID: String) throws {
        try saveAll(summaries, idKeyPath: \.fileID, table: .contentSummaries, scanSessionID: scanSessionID)
    }

    public func saveProjects(_ projects: [ProjectUnit], scanSessionID: String) throws {
        try saveAll(projects, idKeyPath: \.id, table: .projects, scanSessionID: scanSessionID)
    }

    public func saveRelationshipEdges(_ edges: [RelationshipEdge], scanSessionID: String) throws {
        try saveAll(edges, idKeyPath: \.id, table: .relationshipEdges, scanSessionID: scanSessionID)
    }

    public func saveFindings(_ findings: [Finding]) throws {
        try saveAll(findings, idKeyPath: \.id, table: .findings)
    }

    public func saveRecommendations(_ recommendations: [Recommendation], scanSessionID: String) throws {
        try saveAll(recommendations, idKeyPath: \.id, table: .recommendations, scanSessionID: scanSessionID)
    }

    public func savePlan(_ plan: Plan) throws {
        try withTransaction {
            try upsert(plan, id: plan.id, table: .plans)
            try saveAll(plan.actions, idKeyPath: \.id, table: .plannedActions)
        }
    }

    public func saveOperationLog(_ log: OperationLog) throws {
        try upsert(log, id: log.id, table: .operationLogs)
    }

    /// Batch-persists operation logs in a single transaction. Prefer this over
    /// repeated `saveOperationLog(_:)` calls when persisting many logs at once.
    public func saveOperationLogs(_ logs: [OperationLog]) throws {
        try saveAll(logs, idKeyPath: \.id, table: .operationLogs)
    }

    public func saveUndoRecord(_ undo: UndoRecord) throws {
        try upsert(undo, id: undo.id, table: .undoRecords)
    }

    /// Batch-persists undo records in a single transaction. Prefer this over
    /// repeated `saveUndoRecord(_:)` calls when persisting many records at once.
    public func saveUndoRecords(_ records: [UndoRecord]) throws {
        try saveAll(records, idKeyPath: \.id, table: .undoRecords)
    }

    public func saveMemoryRule(_ rule: MemoryRule) throws {
        try upsert(rule, id: rule.id, table: .memoryRules)
    }

    public func saveRegretEvent(_ event: RegretEvent) throws {
        try upsert(event, id: event.id, table: .regretEvents)
    }

    public func saveStorageSnapshot(_ snapshot: StorageSnapshot) throws {
        try upsert(snapshot, id: snapshot.id, table: .storageSnapshots)
    }

    public func saveFileHash(_ entry: FileHashCacheEntry) throws {
        try upsert(entry, id: entry.path, table: .fileHashes)
    }

    public func saveFileHashes(_ entries: [FileHashCacheEntry]) throws {
        try saveAll(entries, idKeyPath: \.path, table: .fileHashes)
    }

    /// Cached full hash for `path`, valid only when size and mtime both match.
    /// Returns nil on any mismatch so the caller re-hashes.
    public func cachedFullHash(
        forPath path: String, sizeBytes: Int64, modifiedAt: Date?, inode: UInt64? = nil, changedAtNanoseconds: Int64? = nil
    ) throws -> String? {
        let rows: [FileHashCacheEntry] = try selectJSON(
            "SELECT json FROM \(SQLiteTable.fileHashes.rawValue) WHERE id = ? LIMIT 1",
            values: [.text(path)],
            as: FileHashCacheEntry.self
        )
        guard let entry = rows.first,
              entry.matches(
                  sizeBytes: sizeBytes,
                  modifiedAt: modifiedAt,
                  inode: inode,
                  changedAtNanoseconds: changedAtNanoseconds
              ) else {
            return nil
        }
        return entry.fullHash
    }

    /// Batch-loads cached full-hash entries for `paths` in chunked `IN` queries
    /// so duplicate detection avoids N+1 actor/SQL round-trips.
    public func cachedFullHashes(forPaths paths: [String]) throws -> [String: FileHashCacheEntry] {
        guard !paths.isEmpty else { return [:] }
        var entriesByPath: [String: FileHashCacheEntry] = [:]
        let uniquePaths = Array(Set(paths))
        let chunkSize = 400
        for start in stride(from: 0, to: uniquePaths.count, by: chunkSize) {
            let chunk = Array(uniquePaths[start..<min(start + chunkSize, uniquePaths.count)])
            let placeholders = Array(repeating: "?", count: chunk.count).joined(separator: ", ")
            let sql = "SELECT json FROM \(SQLiteTable.fileHashes.rawValue) WHERE id IN (\(placeholders))"
            let rows: [FileHashCacheEntry] = try selectJSON(sql, values: chunk.map { .text($0) }, as: FileHashCacheEntry.self)
            for entry in rows {
                entriesByPath[entry.path] = entry
            }
        }
        return entriesByPath
    }

    /// The indexed range contains all descendants. A UTF-16LE database can have
    /// other names in that byte range, so verify the literal slash prefix too.
    public func loadFileRecords(matchingPrefix prefix: String) throws -> [FileRecord] {
        guard !prefix.utf8.contains(0) else { return [] } // POSIX paths cannot contain NUL.
        var base = prefix
        while base.hasSuffix("/") { base.removeLast() }
        // Writes standardize file URLs, which can change the Unicode bytes on macOS.
        // Keep the caller's spelling too for previously stored literal paths.
        let standardized = base.hasPrefix("/") ? URL(fileURLWithPath: base).standardizedFileURL.path : base
        let storedBase = standardized == "/" ? "" : standardized
        let roots = base.utf8.elementsEqual(storedBase.utf8) ? [base] : [base, storedBase]
        let subtree = "file_path = ? OR (file_path >= ? AND file_path < ? AND instr(file_path, ?) = 1)"
        let condition = Array(repeating: subtree, count: roots.count).joined(separator: " OR ")
        let values: [SQLiteValue] = roots.flatMap { root in
            [.text(root), .text(root + "/"), .text(root + "0"), .text(root + "/")]
        }
        return try selectJSON(
            "SELECT json FROM file_records WHERE \(condition) ORDER BY created_at, rowid",
            values: values, as: FileRecord.self
        )
    }

    /// `scanSessionID` stamps rows whose type has no session field of its
    /// own; ScanSessionScoped types extract theirs from the object.
    func saveAll<T: Encodable>(
        _ items: [T], idKeyPath: KeyPath<T, String>, table: SQLiteTable, scanSessionID: String? = nil
    ) throws {
        // Batch all INSERTs inside one explicit transaction. Per-row autocommit
        // inserts are quadratic for large batches (each row pays fsync); a single
        // BEGIN IMMEDIATE/COMMIT keeps bulk persistence linear and atomic.
        try withTransaction {
            // One prepared statement for the whole batch: preparing per row made
            // a million-row save recompile the same SQL a million times.
            var statement: OpaquePointer?
            guard let database else {
                throw DatabaseError.databaseUnavailable
            }
            guard sqlite3_prepare_v2(database, Self.upsertSQL(for: table), -1, &statement, nil) == SQLITE_OK else {
                throw DatabaseError.prepareFailed(lastErrorMessage())
            }
            defer { sqlite3_finalize(statement) }
            for item in items {
                // One pool per row: a scan saves up to a million records in this loop.
                try autoreleasepool {
                    let json = try encodeJSON(item)
                    try bind(
                        upsertValues(
                            item, id: item[keyPath: idKeyPath], table: table, json: json,
                            scanSessionID: scanSessionID),
                        to: statement)
                    let result = sqlite3_step(statement)
                    guard result == SQLITE_DONE || result == SQLITE_ROW else {
                        throw DatabaseError.stepFailed(lastErrorMessage())
                    }
                    sqlite3_reset(statement)
                }
            }
        }
    }

    public func loadFileRecords(for sessionID: String) throws -> [FileRecord] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.fileRecords.rawValue) WHERE scan_session_id = ? ORDER BY created_at",
            values: [.text(sessionID)],
            as: FileRecord.self
        )
    }

    // MARK: Last-session restore

    /// The most recent scan session that completed. Failed and cancelled sessions
    /// are skipped: they hold no results to restore. Running sessions are skipped
    /// too: a session still marked running at launch belongs to a crashed process
    /// (failStaleRunningSessions retires those first).
    public func latestFinishedScanSession() throws -> ScanSession? {
        let sessions: [ScanSession] = try selectJSON(
            """
            SELECT json FROM \(SQLiteTable.scanSessions.rawValue)
            WHERE json_extract(json, '$.status') = 'completed'
            ORDER BY created_at DESC LIMIT 1
            """,
            values: [],
            as: ScanSession.self
        )
        return sessions.first
    }

    /// Most recent completed scan session that persisted at least one file record or finding,
    /// so empty/skipped runs do not overwrite a restorable previous session.
    public func latestRestorableScanSession() throws -> ScanSession? {
        let sessions: [ScanSession] = try selectJSON(
            """
            SELECT s.json FROM \(SQLiteTable.scanSessions.rawValue) s
            WHERE json_extract(s.json, '$.status') = 'completed'
              AND (
                  EXISTS (SELECT 1 FROM \(SQLiteTable.fileRecords.rawValue) f WHERE f.scan_session_id = s.id)
                  OR EXISTS (SELECT 1 FROM \(SQLiteTable.findings.rawValue) fn WHERE fn.scan_session_id = s.id)
              )
            ORDER BY s.created_at DESC LIMIT 1
            """,
            values: [],
            as: ScanSession.self
        )
        return sessions.first
    }

    /// Marks abandoned running sessions as failed so they never read as fresh
    /// results and purgeOldData can retire them. Rows without an owner keep the
    /// insert-time rule. A row with an owner is retired only when that process has
    /// exited, so a long scan that is still running is never failed.
    /// Returns how many sessions were retired.
    @discardableResult
    public func failStaleRunningSessions(olderThan cutoff: Date) throws -> Int {
        let legacy: [ScanSession] = try selectJSON(
            """
            SELECT json FROM \(SQLiteTable.scanSessions.rawValue)
            WHERE json_extract(json, '$.status') = 'running'
              AND json_extract(json, '$.ownerProcessID') IS NULL AND created_at < ?
            """,
            values: [.real(cutoff.timeIntervalSince1970)],
            as: ScanSession.self
        )
        let owned: [ScanSession] = try selectJSON(
            """
            SELECT json FROM \(SQLiteTable.scanSessions.rawValue)
            WHERE json_extract(json, '$.status') = 'running' AND json_extract(json, '$.ownerProcessID') IS NOT NULL
            """,
            values: [],
            as: ScanSession.self
        )
        let abandoned = legacy + owned.filter(Self.ownerHasExited)
        for session in abandoned {
            try execute(
                "UPDATE \(SQLiteTable.scanSessions.rawValue) SET json = json_set(json, '$.status', 'failed') WHERE id = ?",
                values: [.text(session.id)]
            )
        }
        return abandoned.count
    }

    /// True when the process that owns a running session no longer exists.
    static func ownerHasExited(_ session: ScanSession) -> Bool {
        guard let owner = session.ownerProcessID, owner != getpid() else { return false }
        if kill(owner, 0) != 0 {
            // ESRCH: no such process. EPERM means it exists but belongs to another user.
            return errno == ESRCH
        }
        // The PID exists. It is the owner only if its start time matches the recorded one.
        guard let recorded = session.ownerProcessStart, let current = processStartTime(of: owner) else {
            return false
        }
        return recorded != current
    }

    /// Start time of `pid` in microseconds since the epoch, from the kernel process table.
    /// Nil when the process does not exist or cannot be read.
    static func processStartTime(of pid: pid_t) -> Int64? {
        var mib: [Int32] = [CTL_KERN, KERN_PROC, KERN_PROC_PID, pid]
        var info = kinfo_proc()
        var size = MemoryLayout<kinfo_proc>.size
        guard sysctl(&mib, 4, &info, &size, nil, 0) == 0, size == MemoryLayout<kinfo_proc>.size else {
            return nil
        }
        let start = info.kp_proc.p_starttime
        return Int64(start.tv_sec) * 1_000_000 + Int64(start.tv_usec)
    }

    public func loadFindings(for sessionID: String) throws -> [Finding] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.findings.rawValue) WHERE scan_session_id = ? ORDER BY created_at",
            values: [.text(sessionID)],
            as: Finding.self
        )
    }

    public func loadRecommendations(for sessionID: String) throws -> [Recommendation] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.recommendations.rawValue) WHERE scan_session_id = ? ORDER BY created_at",
            values: [.text(sessionID)],
            as: Recommendation.self
        )
    }

    public func loadProjects(for sessionID: String) throws -> [ProjectUnit] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.projects.rawValue) WHERE scan_session_id = ? ORDER BY created_at",
            values: [.text(sessionID)],
            as: ProjectUnit.self
        )
    }

    public func loadRelationshipEdges(for sessionID: String) throws -> [RelationshipEdge] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.relationshipEdges.rawValue) WHERE scan_session_id = ? ORDER BY created_at",
            values: [.text(sessionID)],
            as: RelationshipEdge.self
        )
    }

    public func loadContentSummaries(for sessionID: String) throws -> [ContentSummary] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.contentSummaries.rawValue) WHERE scan_session_id = ? ORDER BY created_at",
            values: [.text(sessionID)],
            as: ContentSummary.self
        )
    }

    /// Fingerprints belong to a scan session (`scan_session_id` is stamped on save
    /// and keyed compositely since schema v7 so rescans never steal prior sessions).
    public func loadFingerprints(forSession sessionID: String) throws -> [FileFingerprint] {
        try selectJSON(
            """
            SELECT json FROM \(SQLiteTable.fingerprints.rawValue)
            WHERE scan_session_id = ?
            ORDER BY created_at
            """,
            values: [.text(sessionID)],
            as: FileFingerprint.self
        )
    }

    /// The newest plan recorded for a scan session (review decisions included).
    public func latestPlan(for sessionID: String) throws -> Plan? {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.plans.rawValue) WHERE scan_session_id = ? ORDER BY created_at DESC LIMIT 1",
            values: [.text(sessionID)],
            as: Plan.self
        ).first
    }

    public func loadPlan(id: String) throws -> Plan? {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.plans.rawValue) WHERE id = ? LIMIT 1",
            values: [.text(id)],
            as: Plan.self
        ).first
    }

    /// Inserts `rule` only when no rule with the same identity already exists,
    /// returning that existing rule instead. One synchronous transaction closes
    /// the check-then-act gap: two concurrent learners could otherwise both
    /// load "no rule" across awaits and both insert a duplicate row.
    public func saveMemoryRuleIfAbsent(
        _ rule: MemoryRule,
        scopeType: String,
        scopeValue: String,
        actionType: ActionType?,
        ruleType: MemoryRuleType,
        matchOnRuleText: Bool
    ) throws -> MemoryRule? {
        try withTransaction {
            let existing: [MemoryRule] = try selectJSON(
                """
                SELECT json FROM \(SQLiteTable.memoryRules.rawValue)
                WHERE json_extract(json, '$.scopeType') = ?
                  AND json_extract(json, '$.scopeValue') = ?
                  AND json_extract(json, '$.ruleType') = ?
                  AND json_extract(json, '$.actionType') IS ?
                ORDER BY created_at DESC
                """,
                values: [
                    .text(scopeType),
                    .text(scopeValue),
                    .text(ruleType.rawValue),
                    actionType.map { .text($0.rawValue) } ?? .null
                ],
                as: MemoryRule.self
            )
            let match = existing.first { !matchOnRuleText || $0.rule == rule.rule }
            guard let match else {
                try upsert(rule, id: rule.id, table: .memoryRules)
                return nil
            }
            return match
        }
    }

    public func loadMemoryRules() throws -> [MemoryRule] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.memoryRules.rawValue) ORDER BY created_at DESC",
            values: [],
            as: MemoryRule.self
        )
    }

    public func loadUndoRecords() throws -> [UndoRecord] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.undoRecords.rawValue) ORDER BY created_at DESC",
            values: [],
            as: UndoRecord.self
        )
    }

    /// Loads only the undo records that belong to the same operation log
    /// (i.e. sibling records for the same action). Uses the dedicated
    /// `operation_log_id` column added in schema v3.
    public func loadUndoRecords(operationLogID: String) throws -> [UndoRecord] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.undoRecords.rawValue) WHERE operation_log_id = ? ORDER BY created_at DESC",
            values: [.text(operationLogID)],
            as: UndoRecord.self
        )
    }

    /// Interrupted operations: pending undo records older than the grace window,
    /// with their operation logs. The startup sweep surfaces these so a crash
    /// between the filesystem mutation and the finalize write leaves a visible,
    /// recoverable trail (original path lives in the log's beforeState).
    public func loadStalePendingUndos(olderThan cutoff: Date) throws -> [(undo: UndoRecord, log: OperationLog?)] {
        guard !isUnavailable else {
            throw DatabaseError.databaseUnavailable
        }
        let records: [UndoRecord] = try selectJSON(
            "SELECT json FROM \(SQLiteTable.undoRecords.rawValue) WHERE status = 'pending' AND created_at < ?",
            values: [.real(cutoff.timeIntervalSince1970)],
            as: UndoRecord.self
        )
        return try records.map { undo in
            (undo, try loadOperationLog(id: undo.operationLogID))
        }
    }

    public func loadOperationLog(id: String) throws -> OperationLog? {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.operationLogs.rawValue) WHERE id = ? LIMIT 1",
            values: [.text(id)],
            as: OperationLog.self
        ).first
    }

    public func recentPlans(limit: Int = 10) throws -> [Plan] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.plans.rawValue) ORDER BY created_at DESC LIMIT ?",
            values: [.integer(Int64(limit))],
            as: Plan.self
        )
    }

    /// Loads recently executed actions directly via SQL JSON extraction without
    /// decoding every full `Plan` row in the database.
    public func loadRecentExecutedActions(limit: Int = 200) throws -> [PlannedAction] {
        guard limit > 0 else { return [] }
        let rows: [PlannedAction] = try selectJSON(
            """
            SELECT json FROM (
                SELECT pa.json AS json, json_extract(pa.json, '$.executedAt') AS executed_at
                FROM \(SQLiteTable.plannedActions.rawValue) pa
                WHERE json_extract(pa.json, '$.executedAt') IS NOT NULL
                UNION ALL
                SELECT j.value AS json, json_extract(j.value, '$.executedAt') AS executed_at
                FROM \(SQLiteTable.plans.rawValue) p, json_each(p.json, '$.originalActions') j
                WHERE json_type(p.json, '$.originalActions') = 'array'
                  AND json_extract(j.value, '$.executedAt') IS NOT NULL
                UNION ALL
                SELECT j.value AS json, json_extract(j.value, '$.executedAt') AS executed_at
                FROM \(SQLiteTable.plans.rawValue) p, json_each(p.json, '$.actions') j
                WHERE json_type(p.json, '$.actions') = 'array'
                  AND json_extract(j.value, '$.executedAt') IS NOT NULL
            )
            ORDER BY executed_at DESC
            """,
            values: [],
            as: PlannedAction.self
        )
        var seenIDs = Set<String>()
        var unique: [PlannedAction] = []
        unique.reserveCapacity(min(rows.count, limit))
        for action in rows where seenIDs.insert(action.id).inserted {
            unique.append(action)
            if unique.count >= limit { break }
        }
        return unique
    }

    /// One snapshot by ID, however old. Nil when no such snapshot exists.
    public func storageSnapshot(id: String) throws -> StorageSnapshot? {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.storageSnapshots.rawValue) WHERE id = ? LIMIT 1",
            values: [.text(id)],
            as: StorageSnapshot.self
        ).first
    }

    public func recentSnapshots(limit: Int = 30) throws -> [StorageSnapshot] {
        try selectJSON(
            "SELECT json FROM \(SQLiteTable.storageSnapshots.rawValue) ORDER BY created_at DESC LIMIT ?",
            values: [.integer(Int64(limit))],
            as: StorageSnapshot.self
        )
    }

    public func snapshotComparison() async throws -> (current: StorageSnapshot?, previous: StorageSnapshot?, delta: Int64) {
        let snapshots = try recentSnapshots(limit: 2)
        let current = snapshots.first
        let previous = snapshots.count > 1 ? snapshots[1] : nil
        let delta = (current?.totalBytes ?? 0) - (previous?.totalBytes ?? 0)
        return (current, previous, delta)
    }

    public func purgeOldData(keepingDays: Int = 90) throws {
        let cutoffDate = Calendar.current.date(byAdding: .day, value: -keepingDays, to: Date())?.timeIntervalSince1970 ?? 0
        let deletedRows = try withTransaction {
            var count = 0
            func executeCounting(_ sql: String, values: [SQLiteValue]) throws {
                try execute(sql, values: values)
                count += changedRowCount()
            }
            try executeCounting(
                "DELETE FROM \(SQLiteTable.scanSessions.rawValue) WHERE created_at < ? AND json_extract(json, '$.status') != 'running'",
                values: [.real(cutoffDate)]
            )
            let sessionTables: [SQLiteTable] = [
                .fileRecords, .fingerprints, .contentSummaries, .projects,
                .findings, .recommendations, .plannedActions, .relationshipEdges
            ]
            let sessionsTable = SQLiteTable.scanSessions.rawValue
            for table in sessionTables {
                try executeCounting(
                    "DELETE FROM \(table.rawValue) WHERE scan_session_id IS NOT NULL "
                        + "AND scan_session_id NOT IN (SELECT id FROM \(sessionsTable))",
                    values: [])
            }
            try executeCounting(
                "DELETE FROM \(SQLiteTable.fingerprints.rawValue) WHERE scan_session_id IS NULL "
                    + "AND id NOT IN (SELECT json_extract(json, '$.id') FROM \(SQLiteTable.fileRecords.rawValue))",
                values: [])
            try executeCounting(
                "DELETE FROM \(SQLiteTable.plans.rawValue) "
                    + "WHERE scan_session_id NOT IN (SELECT id FROM \(sessionsTable))",
                values: [])
            let allUndos = try loadUndoRecords()
            let now = Date()
            for undo in allUndos where (undo.status == .expired || undo.status == .failed) || (undo.validUntil.map { $0 < now } ?? false) {
                try executeCounting("DELETE FROM \(SQLiteTable.undoRecords.rawValue) WHERE id = ?", values: [.text(undo.id)])
            }
            try executeCounting(
                "DELETE FROM \(SQLiteTable.operationLogs.rawValue) WHERE created_at < ? "
                    + "AND id NOT IN (SELECT operation_log_id FROM \(SQLiteTable.undoRecords.rawValue) "
                    + "WHERE operation_log_id IS NOT NULL)",
                values: [.real(cutoffDate)]
            )
            return count
        }

        // VACUUM cannot execute inside a transaction.
        if deletedRows > 0 {
            try execute("VACUUM", values: [])
        }
    }

    /// Rows changed by the most recent statement on this connection.
    private func changedRowCount() -> Int {
        guard let database else { return 0 }
        return Int(sqlite3_changes(database))
    }

    private static func migrate(database: OpaquePointer) throws {
        // Refuse a file from a newer build before anything is written: switching to
        // WAL, creating tables and creating indexes all modify the file.
        let currentVersion = try getUserVersion(database: database)
        try Self.refuseNewerSchema(currentVersion)
        do {
            try executeMigration("PRAGMA journal_mode=WAL", database: database)
        } catch {
            Self.logger.warning("WAL mode failed, falling back to non-WAL mode: \(error.localizedDescription)")
        }
        try executeMigration("PRAGMA foreign_keys=ON", database: database)
        try executeMigration("PRAGMA synchronous=FULL", database: database)
        try executeMigration("PRAGMA busy_timeout=5000", database: database)
        try ensureBaseSchema(database: database)

        if currentVersion < 2 {
            try setUserVersion(2, database: database)
        }
        try migrateV3ToV5(database: database, currentVersion: currentVersion)
        if currentVersion < 6 {
            try setUserVersion(6, database: database)
        }
        if currentVersion < 7 {
            try runMigrationStep(7, database: database) {
                try migrateV7(database: database)
            }
        }
        if currentVersion < 8 {
            try runMigrationStep(8, database: database) {
                try migrateV8(database: database)
            }
        }
    }

    private static func ensureBaseSchema(database: OpaquePointer) throws {
        for table in SQLiteTable.allCases {
            try executeMigration("""
            CREATE TABLE IF NOT EXISTS \(table.rawValue) (
                id TEXT PRIMARY KEY NOT NULL,
                scan_session_id TEXT,
                created_at REAL NOT NULL,
                json TEXT NOT NULL
            )
            """, database: database)
            try executeMigration("CREATE INDEX IF NOT EXISTS idx_\(table.rawValue)_scan_session_id ON \(table.rawValue)(scan_session_id)", database: database)
            try executeMigration("CREATE INDEX IF NOT EXISTS idx_\(table.rawValue)_created_at ON \(table.rawValue)(created_at)", database: database)
        }
    }

    private static func migrateV3ToV5(database: OpaquePointer, currentVersion: Int32) throws {
        if currentVersion < 3 {
            try runMigrationStep(3, database: database) {
                if !hasColumn("undo_records", "operation_log_id", database: database) {
                    try executeMigration("ALTER TABLE undo_records ADD COLUMN operation_log_id TEXT", database: database)
                }
                try executeMigration(
                    "UPDATE undo_records SET operation_log_id = json_extract(json, '$.operationLogID') WHERE operation_log_id IS NULL",
                    database: database
                )
                try executeMigration(
                    "CREATE INDEX IF NOT EXISTS idx_undo_records_operation_log_id ON undo_records(operation_log_id)",
                    database: database)
            }
        }
        if currentVersion < 4 {
            try runMigrationStep(4, database: database) {
                if !hasColumn("undo_records", "status", database: database) {
                    try executeMigration("ALTER TABLE undo_records ADD COLUMN status TEXT", database: database)
                }
                try executeMigration(
                    "UPDATE undo_records SET status = json_extract(json, '$.status') WHERE status IS NULL",
                    database: database
                )
                try executeMigration("CREATE INDEX IF NOT EXISTS idx_undo_records_status ON undo_records(status)", database: database)
            }
        }
        if currentVersion < 5 {
            try runMigrationStep(5, database: database) {
                if !hasColumn("file_records", "file_path", database: database) {
                    try executeMigration("ALTER TABLE file_records ADD COLUMN file_path TEXT", database: database)
                }
                try executeMigration(
                    "UPDATE file_records SET file_path = json_extract(json, '$.url') WHERE file_path IS NULL",
                    database: database
                )
                try executeMigration("CREATE INDEX IF NOT EXISTS idx_file_records_file_path ON file_records(file_path)", database: database)
                try executeMigration("""
                CREATE TABLE IF NOT EXISTS file_hashes (
                    id TEXT PRIMARY KEY NOT NULL,
                    scan_session_id TEXT,
                    created_at REAL NOT NULL,
                    json TEXT NOT NULL
                )
                """, database: database)
                try executeMigration("CREATE INDEX IF NOT EXISTS idx_file_hashes_scan_session_id ON file_hashes(scan_session_id)", database: database)
                try executeMigration("CREATE INDEX IF NOT EXISTS idx_file_hashes_created_at ON file_hashes(created_at)", database: database)
            }
        }
    }

    private static let sessionScopedTables: Set<SQLiteTable> = [
        .fileRecords, .fingerprints, .contentSummaries, .projects,
        .relationshipEdges, .findings, .recommendations
    ]

    // Prefer the exact legacy file ID, then seek directly to any pre-scoped rows.
    static let fingerprintBackfillSQL = """
        UPDATE fingerprints SET scan_session_id = COALESCE(
            (SELECT fr.scan_session_id FROM file_records fr WHERE fr.id = fingerprints.id LIMIT 1),
            (SELECT fr.scan_session_id FROM file_records fr
             WHERE fr.id >= fingerprints.id || '::' AND fr.id < fingerprints.id || ':;'
               AND instr(fr.id, fingerprints.id || '::') = 1 LIMIT 1)
        ) WHERE scan_session_id IS NULL
        """

    private static func migrateV7(database: OpaquePointer) throws {
        try executeMigration(fingerprintBackfillSQL, database: database)
        // Composite row keys prevent rescans from stealing unchanged StableFileID rows from prior sessions.
        for table in sessionScopedTables {
            try executeMigration(
                """
                UPDATE \(table.rawValue)
                SET id = id || '::' || scan_session_id
                WHERE scan_session_id IS NOT NULL
                  AND scan_session_id != ''
                  AND substr(id, -length('::' || scan_session_id)) != '::' || scan_session_id
                """,
                database: database
            )
        }
        try repairV5FilePaths(database: database)
    }

    private static func repairV5FilePaths(database: OpaquePointer) throws {
        // Repair v5 file_path backfill where json_extract(json, '$.url') wrote file:///... URLs.
        var selectStmt: OpaquePointer?
        let selectSQL = """
            SELECT id, json_extract(json, '$.url') FROM file_records
            WHERE file_path IS NULL OR file_path LIKE 'file://%'
            """
        guard sqlite3_prepare_v2(database, selectSQL, -1, &selectStmt, nil) == SQLITE_OK else {
            throw DatabaseError.migrationFailed("Unable to prepare v7 file_path repair query.")
        }
        defer { sqlite3_finalize(selectStmt) }
        var updates: [(id: String, path: String)] = []
        while sqlite3_step(selectStmt) == SQLITE_ROW {
            guard let idPtr = sqlite3_column_text(selectStmt, 0),
                  let urlPtr = sqlite3_column_text(selectStmt, 1) else { continue }
            let rowID = String(cString: idPtr)
            let rawURL = String(cString: urlPtr)
            let resolvedPath = URL(string: rawURL)?.standardizedFileURL.path ?? rawURL
            updates.append((rowID, resolvedPath))
        }
        var updateStmt: OpaquePointer?
        guard sqlite3_prepare_v2(database, "UPDATE file_records SET file_path = ? WHERE id = ?", -1, &updateStmt, nil) == SQLITE_OK else {
            throw DatabaseError.migrationFailed("Unable to prepare v7 file_path update.")
        }
        defer { sqlite3_finalize(updateStmt) }
        for item in updates {
            _ = sqlite3_reset(updateStmt)
            _ = sqlite3_bind_text(updateStmt, 1, item.path, -1, sqliteTransient)
            _ = sqlite3_bind_text(updateStmt, 2, item.id, -1, sqliteTransient)
            guard sqlite3_step(updateStmt) == SQLITE_DONE else {
                throw DatabaseError.migrationFailed("Failed to update repaired file_path in v7 migration.")
            }
        }
    }

    /// Highest user_version this build migrates to.
    static let schemaVersion: Int32 = 8

    /// A file written by a newer build may hold tables and columns this build
    /// does not know. Refuse it rather than write to it.
    private static func refuseNewerSchema(_ version: Int32) throws {
        guard version <= schemaVersion else {
            throw DatabaseError.migrationFailed(
                "The database schema is version \(version), newer than this app supports (\(schemaVersion)).")
        }
    }

    private static func getUserVersion(database: OpaquePointer) throws -> Int32 {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(database, "PRAGMA user_version", -1, &statement, nil) == SQLITE_OK else {
            return 0
        }
        defer { sqlite3_finalize(statement) }
        if sqlite3_step(statement) == SQLITE_ROW {
            return sqlite3_column_int(statement, 0)
        }
        return 0
    }

    private static func setUserVersion(_ version: Int32, database: OpaquePointer) throws {
        // PRAGMA statements do not accept bound parameters, so the version must be
        // inlined. `version` is a hardcoded code constant, never user input, so this
        // cannot be a SQL-injection vector.
        let sql = "PRAGMA user_version = \(version)"
        try executeMigration(sql, database: database)
    }

    /// Runs one migration version step atomically: every statement in the step
    /// commits together with the user_version bump, or none of them do. A crash
    /// mid-migration therefore cannot leave a schema change applied while
    /// user_version still says the step is unapplied (which would make the next
    /// launch re-run ALTER TABLE on an existing column and brick the open path).
    private static func runMigrationStep(_ version: Int32, database: OpaquePointer, _ statements: () throws -> Void) throws {
        try executeMigration("BEGIN IMMEDIATE", database: database)
        do {
            try statements()
            try setUserVersion(version, database: database)
            try executeMigration("COMMIT", database: database)
        } catch {
            try? executeMigration("ROLLBACK", database: database)
            throw error
        }
    }

    /// True when `table` already carries `column` (PRAGMA table_info). Lets
    /// ALTER TABLE steps self-heal a database that half-ran a migration.
    /// `table` is always a code constant, never user input.
    static func hasColumn(_ table: String, _ column: String, database: OpaquePointer) -> Bool {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(database, "PRAGMA table_info(\(table))", -1, &statement, nil) == SQLITE_OK else {
            return false
        }
        defer { sqlite3_finalize(statement) }
        while sqlite3_step(statement) == SQLITE_ROW {
            if let name = sqlite3_column_text(statement, 1), String(cString: name) == column {
                return true
            }
        }
        return false
    }

    static func executeMigration(_ sql: String, database: OpaquePointer) throws {
        var errorMessage: UnsafeMutablePointer<CChar>?
        let result = sqlite3_exec(database, sql, nil, nil, &errorMessage)
        guard result == SQLITE_OK else {
            let message = errorMessage.map { String(cString: $0) } ?? String(localized: "Unknown SQLite migration error.", comment: "Fallback error for unknown SQLite migration failure")
            if let errorMessage {
                sqlite3_free(errorMessage)
            }
            throw DatabaseError.migrationFailed(message)
        }
    }

    func upsert<T: Encodable>(_ object: T, id: String, table: SQLiteTable) throws {
        let json = try encodeJSON(object)
        try execute(Self.upsertSQL(for: table), values: upsertValues(object, id: id, table: table, json: json))
    }

    private func encodeJSON<T: Encodable>(_ object: T) throws -> String {
        let data: Data
        do {
            data = try encoder.encode(object)
        } catch {
            throw DatabaseError.encodingFailed(error.localizedDescription)
        }
        guard let json = String(data: data, encoding: .utf8) else {
            throw DatabaseError.encodingFailed(String(localized: "Encoded JSON was not valid UTF-8.", comment: "Error when encoded JSON is not valid UTF-8"))
        }
        return json
    }

    /// The upsert statement for `table`. Use ON CONFLICT to preserve the
    /// original created_at timestamp on updates: INSERT OR REPLACE would
    /// delete-and-reinsert, resetting created_at and making purgeOldData()
    /// unable to age-out records that were re-saved.
    static func upsertSQL(for table: SQLiteTable) -> String {
        if table == .undoRecords {
            // undo_records carries dedicated columns (v3: operation_log_id,
            // v4: status) so sibling lookups and the pending-operations sweep
            // avoid full-table JSON scans.
            return """
            INSERT INTO \(table.rawValue) (id, scan_session_id, operation_log_id, status, created_at, json)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                json = excluded.json,
                scan_session_id = excluded.scan_session_id,
                operation_log_id = excluded.operation_log_id,
                status = excluded.status
            """
        } else if table == .fileRecords {
            // file_records carries file_path (v5) so prefix lookups use the
            // index instead of scanning every JSON blob.
            return """
            INSERT INTO \(table.rawValue) (id, scan_session_id, file_path, created_at, json)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                json = excluded.json,
                scan_session_id = excluded.scan_session_id,
                file_path = excluded.file_path
            """
        } else if table == .screenshotRenames {
            return """
            INSERT INTO \(table.rawValue) (id, scan_session_id, batch_id, status, created_at, json)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                json = excluded.json,
                batch_id = excluded.batch_id,
                status = excluded.status
            """
        } else {
            return """
            INSERT INTO \(table.rawValue) (id, scan_session_id, created_at, json)
            VALUES (?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                json = excluded.json,
                scan_session_id = excluded.scan_session_id
            """
        }
    }

    private func storageID(for rawID: String, table: SQLiteTable, scanSessionID: String?) -> String {
        guard Self.sessionScopedTables.contains(table), let scanSessionID, !scanSessionID.isEmpty else {
            return rawID
        }
        let suffix = "::" + scanSessionID
        return rawID.hasSuffix(suffix) ? rawID : rawID + suffix
    }

    /// Bound parameter list matching `upsertSQL(for:)` for the same table.
    private func upsertValues<T: Encodable>(
        _ object: T, id: String, table: SQLiteTable, json: String, scanSessionID: String? = nil
    ) -> [SQLiteValue] {
        // An explicit session wins (types without a session field); otherwise
        // extract it from the object.
        let scanSessionID = scanSessionID ?? extractScanSessionID(from: object)
        let rowID = storageID(for: id, table: table, scanSessionID: scanSessionID)
        let operationLogID = extractOperationLogID(from: object)
        let filePath = extractFilePath(from: object)
        let now = Date().timeIntervalSince1970
        if table == .undoRecords {
            return [
                .text(rowID),
                scanSessionID.map { .text($0) } ?? .null,
                operationLogID.map { .text($0) } ?? .null,
                (object as? UndoRecord).map { .text($0.status.rawValue) } ?? .null,
                .real(now),
                .text(json)
            ]
        }
        if table == .fileRecords {
            return [
                .text(rowID),
                scanSessionID.map { .text($0) } ?? .null,
                filePath.map { .text($0) } ?? .null,
                .real(now),
                .text(json)
            ]
        }
        if table == .screenshotRenames {
            let record = object as? ScreenshotRenameRecord
            return [
                .text(rowID),
                scanSessionID.map { .text($0) } ?? .null,
                record?.batchID.map { .text($0) } ?? .null,
                record.map { .text($0.status.rawValue) } ?? .null,
                .real(record?.createdAt.timeIntervalSince1970 ?? now),
                .text(json)
            ]
        }
        return [
            .text(rowID),
            scanSessionID.map { .text($0) } ?? .null,
            .real(now),
            .text(json)
        ]
    }

    private func extractOperationLogID<T>(from object: T) -> String? {
        (object as? UndoRecord)?.operationLogID
    }

    private func extractFilePath<T>(from object: T) -> String? {
        (object as? FileRecord)?.url.standardizedFileURL.path
    }

    private func extractScanSessionID<T>(from object: T) -> String? {
        // ScanSession uses its own id as the session identifier.
        if let value = object as? ScanSession {
            return value.id
        }
        // Types that belong to a scan session return its ID directly.
        if let value = object as? ScanSessionScoped {
            return value.scanSessionID
        }
        return nil
    }

    func execute(_ sql: String, values: [SQLiteValue]) throws {
        guard !isUnavailable else {
            throw DatabaseError.databaseUnavailable
        }
        var statement: OpaquePointer?
        guard let database else {
            throw DatabaseError.databaseUnavailable
        }
        guard sqlite3_prepare_v2(database, sql, -1, &statement, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastErrorMessage())
        }
        defer {
            sqlite3_finalize(statement)
        }
        try bind(values, to: statement)
        let result = sqlite3_step(statement)
        guard result == SQLITE_DONE || result == SQLITE_ROW else {
            throw DatabaseError.stepFailed(lastErrorMessage())
        }
    }

    /// Runs `body` inside one explicit transaction (BEGIN IMMEDIATE/COMMIT with
    /// ROLLBACK on error). Nested calls reuse the already-open outer transaction
    /// instead of opening another one, so callers can compose bulk persist paths
    /// (e.g. savePlan wrapping saveAll) without transaction conflicts.
    func withTransaction<T>(_ body: () throws -> T) throws -> T {
        guard !isInTransaction else {
            return try body()
        }
        try execute("BEGIN IMMEDIATE", values: [])
        isInTransaction = true
        do {
            let result = try body()
            try execute("COMMIT", values: [])
            isInTransaction = false
            return result
        } catch {
            isInTransaction = false
            try? execute("ROLLBACK", values: [])
            throw error
        }
    }

    func selectJSON<T: Decodable>(_ sql: String, values: [SQLiteValue], as type: T.Type) throws -> [T] {
        guard !isUnavailable else {
            throw DatabaseError.databaseUnavailable
        }
        var statement: OpaquePointer?
        guard let database else {
            throw DatabaseError.databaseUnavailable
        }
        guard sqlite3_prepare_v2(database, sql, -1, &statement, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastErrorMessage())
        }
        defer {
            sqlite3_finalize(statement)
        }
        try bind(values, to: statement)

        var output: [T] = []
        while true {
            let stepResult = sqlite3_step(statement)
            guard stepResult == SQLITE_ROW || stepResult == SQLITE_DONE else {
                // A mid-loop error (corruption, I/O failure) must surface —
                // silently returning partial rows would masquerade as a
                // complete result set.
                throw DatabaseError.stepFailed(lastErrorMessage())
            }
            guard stepResult == SQLITE_ROW else {
                break
            }
            let decoded: T? = try autoreleasepool {
                guard let textPointer = sqlite3_column_text(statement, 0) else {
                    return nil
                }
                let json = String(cString: textPointer)
                guard let data = json.data(using: .utf8) else {
                    throw DatabaseError.decodingFailed(String(
                        localized: "Stored JSON was not UTF-8.",
                        comment: "Error when stored JSON cannot be decoded as UTF-8"
                    ))
                }
                do {
                    return try decoder.decode(T.self, from: data)
                } catch {
                    throw DatabaseError.decodingFailed(error.localizedDescription)
                }
            }
            if let decoded {
                output.append(decoded)
            }
        }
        return output
    }

    private func bind(_ values: [SQLiteValue], to statement: OpaquePointer?) throws {
        for (index, value) in values.enumerated() {
            let bindIndex = Int32(index + 1)
            let result: Int32
            switch value {
            case .text(let string):
                result = sqlite3_bind_text(statement, bindIndex, string, -1, sqliteTransient)
            case .integer(let int):
                result = sqlite3_bind_int64(statement, bindIndex, int)
            case .real(let double):
                result = sqlite3_bind_double(statement, bindIndex, double)
            case .null:
                result = sqlite3_bind_null(statement, bindIndex)
            }
            guard result == SQLITE_OK else {
                throw DatabaseError.bindFailed(lastErrorMessage())
            }
        }
    }

    private func lastErrorMessage() -> String {
        guard let database, let error = sqlite3_errmsg(database) else {
            return String(localized: "Unknown SQLite error.", comment: "Fallback error message for unknown SQLite error")
        }
        return String(cString: error)
    }
}
