import Foundation
@testable import MacOSCleanerCore
import SQLite3
import XCTest

extension SQLiteStoreWave2Tests {
    func testFingerprintBackfillUsesAtMostOneFullScanAcrossLibrarySizes() {
        for size: Int32 in [1, 17, 129, 513] {
            var handle: OpaquePointer?
            XCTAssertEqual(sqlite3_open(":memory:", &handle), SQLITE_OK)
            defer { sqlite3_close(handle) }
            let schema = """
            CREATE TABLE file_records (id TEXT PRIMARY KEY, scan_session_id TEXT);
            CREATE TABLE fingerprints (id TEXT PRIMARY KEY, scan_session_id TEXT);
            """
            XCTAssertEqual(sqlite3_exec(handle, schema, nil, nil, nil), SQLITE_OK)
            let fill = """
            WITH RECURSIVE rows(i) AS (VALUES(1) UNION ALL SELECT i + 1 FROM rows WHERE i < ?)
            INSERT INTO fingerprints SELECT 'file-' || i, NULL FROM rows
            """
            var insert: OpaquePointer?
            XCTAssertEqual(sqlite3_prepare_v2(handle, fill, -1, &insert, nil), SQLITE_OK)
            defer { sqlite3_finalize(insert) }
            sqlite3_bind_int(insert, 1, size)
            XCTAssertEqual(sqlite3_step(insert), SQLITE_DONE)
            let scoped = "INSERT INTO file_records SELECT id || '::s', 's' FROM fingerprints"
            XCTAssertEqual(sqlite3_exec(handle, scoped, nil, nil, nil), SQLITE_OK)
            var query: OpaquePointer?
            XCTAssertEqual(sqlite3_prepare_v2(handle, SQLiteStore.fingerprintBackfillSQL, -1, &query, nil), SQLITE_OK)
            defer { sqlite3_finalize(query) }
            XCTAssertEqual(sqlite3_step(query), SQLITE_DONE)
            XCTAssertEqual(sqlite3_changes(handle), size)
            XCTAssertLessThanOrEqual(sqlite3_stmt_status(query, SQLITE_STMTSTATUS_FULLSCAN_STEP, 0), size)
        }
    }

    func testV7MigrationScopesOnlyLiteralSessionAndFileIDs() throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: "V7-IDs-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        for (index, pragma) in SQLiteEncodingFixtures.pragmas.enumerated() {
            let dbURL = root.appendingPathComponent("legacy-\(index).sqlite")
            SQLiteEncodingFixtures.initialize(at: dbURL, pragma: pragma)
            try checkScopedKeys(at: dbURL)
        }
    }

    private func checkScopedKeys(at dbURL: URL) throws {
        try seedV6Database(at: dbURL)
        var handle: OpaquePointer?
        XCTAssertEqual(sqlite3_open(dbURL.path, &handle), SQLITE_OK)
        defer { sqlite3_close(handle) }
        // Each fixture records an independent oracle before migration. "decoy" is
        // a different string that LIKE would accept as the session's suffix.
        let seed = """
        CREATE TABLE examples (id TEXT, session TEXT, file_id TEXT, wanted TEXT);
        WITH sessions(session, decoy) AS (VALUES ('s%', 'sibling'), ('s_', 'sx'), ('S', 's')),
        forms(kind) AS (VALUES ('bare'), ('scoped-file'), ('scoped-both'), ('decoy'), ('missing')),
        names AS (SELECT session, decoy, kind, 'fp-' || session || '-' || kind AS base FROM sessions, forms),
        ids AS (SELECT *, CASE kind WHEN 'scoped-both' THEN base || '::' || session
              WHEN 'decoy' THEN base || '::' || decoy ELSE base END AS fp FROM names)
        INSERT INTO examples SELECT fp, CASE WHEN kind != 'missing' THEN session END,
            CASE kind WHEN 'scoped-file' THEN fp || '::' || session WHEN 'missing' THEN NULL ELSE fp END,
            CASE WHEN kind IN ('scoped-both', 'missing') THEN fp ELSE fp || '::' || session END FROM ids;
        INSERT INTO file_records (id, scan_session_id, created_at, json, file_path)
            SELECT file_id, session, 1, '{}', '/fixture' FROM examples WHERE file_id IS NOT NULL;
        INSERT INTO examples VALUES ('fp-encoding', NULL, NULL, 'fp-encoding');
        INSERT INTO file_records (id, scan_session_id, created_at, json, file_path)
            VALUES ('fp-encoding:ĺwrong', 'wrong', 1, '{}', '/unrelated');
        INSERT INTO fingerprints (id, scan_session_id, created_at, json)
            SELECT id, NULL, 1, '{}' FROM examples;
        """
        XCTAssertEqual(sqlite3_exec(handle, seed, nil, nil, nil), SQLITE_OK)
        _ = try SQLiteStore(databaseURL: dbURL)
        let sql = """
        SELECT COUNT(*) FROM examples e LEFT JOIN fingerprints f ON f.id = e.wanted
            WHERE f.id IS NULL OR f.scan_session_id IS NOT e.session
        """
        var query: OpaquePointer?
        XCTAssertEqual(sqlite3_prepare_v2(handle, sql, -1, &query, nil), SQLITE_OK)
        defer { sqlite3_finalize(query) }
        XCTAssertEqual(sqlite3_step(query), SQLITE_ROW)
        XCTAssertEqual(sqlite3_column_int(query, 0), 0)
    }
}

/// SQLite stores BINARY indices in the database's chosen text encoding.
enum SQLiteEncodingFixtures {
    static let pragmas = ["PRAGMA encoding='UTF-8'", "PRAGMA encoding='UTF-16le'", "PRAGMA encoding='UTF-16be'"]

    static func initialize(at url: URL, pragma: String) {
        var handle: OpaquePointer?
        XCTAssertEqual(sqlite3_open(url.path, &handle), SQLITE_OK)
        defer { sqlite3_close(handle) }
        XCTAssertEqual(sqlite3_exec(handle, pragma, nil, nil, nil), SQLITE_OK)
        // SQLite persists the encoding in the header on the first schema write.
        XCTAssertEqual(sqlite3_exec(handle, "CREATE TABLE encoding_anchor(x); DROP TABLE encoding_anchor;", nil, nil, nil), SQLITE_OK)
    }
}
