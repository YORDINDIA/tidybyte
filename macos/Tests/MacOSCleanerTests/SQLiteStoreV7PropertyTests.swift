import Foundation
@testable import MacOSCleanerCore
import SQLite3
import XCTest

extension SQLiteStoreWave2Tests {
    func testV7MigrationScopesOnlyLiteralSessionAndFileIDs() throws {
        let root = try TestFixtures.makeTemporaryDirectory(named: "V7-IDs-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: root) }
        let dbURL = root.appendingPathComponent("legacy.sqlite")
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
