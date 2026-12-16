import XCTest
@testable import Tidybyte

final class LibraryAnalysisStoreTests: XCTestCase {
    private var directory: URL!
    private var file: URL { directory.appending(path: "analysis.log") }

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString, directoryHint: .isDirectory)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    private func row(_ id: String, modified: Date? = Date(timeIntervalSince1970: 1_000)) -> LibraryAnalysisRecord {
        var record = LibraryAnalysisRecord(id: id, modified: modified, pipeline: 1)
        record.scores = ["meals": 0.9]
        record.labels = ["food": 0.8]
        return record
    }

    func testRowsSurviveReopen() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        try await store.append([row("a"), row("b")])

        let reopened = LibraryAnalysisStore(directory: directory)
        try await reopened.load()
        let records = await reopened.records
        XCTAssertEqual(records, ["a": row("a"), "b": row("b")])
    }

    func testTornLastLineIsCutOff() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        try await store.append([row("a")])
        var data = try Data(contentsOf: file)
        data.append(Data("{\"i\":\"b\",\"p\":1".utf8))
        try data.write(to: file)

        let reopened = LibraryAnalysisStore(directory: directory)
        try await reopened.load()
        let ids = await reopened.records.keys.sorted()
        XCTAssertEqual(ids, ["a"])
        let text = try String(contentsOf: file, encoding: .utf8)
        XCTAssertFalse(text.contains("\"i\":\"b\""))
    }

    func testOtherVersionIsBackedUpAndStartsEmpty() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data("{\"format\":\"tidybyte.organize.analysis\",\"version\":99}\n{\"i\":\"a\"}\n".utf8).write(to: file)

        let store = LibraryAnalysisStore(directory: directory)
        try await store.load()
        let isEmpty = await store.records.isEmpty
        XCTAssertTrue(isEmpty)
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.appendingPathExtension("bak").path))
    }

    func testCompactKeepsLiveIdsAndTheLatestRow() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        try await store.append([row("a"), row("b")])
        try await store.append([row("a", modified: Date(timeIntervalSince1970: 2_000))])
        try await store.compact(keeping: ["a"])

        let records = await store.records
        XCTAssertEqual(records.keys.sorted(), ["a"])
        XCTAssertEqual(records["a"]?.modified, Date(timeIntervalSince1970: 2_000))
        let lines = try String(contentsOf: file, encoding: .utf8).split(separator: "\n")
        XCTAssertEqual(lines.count, 2, "header plus one row")
    }

    func testBatchesWriteEveryRowOnItsOwnLine() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        try await store.append((0..<450).map { row("p\($0)") })
        let lines = try String(contentsOf: file, encoding: .utf8).split(separator: "\n")
        XCTAssertEqual(lines.count, 451, "header plus 450 rows")
    }

    func testRowsHoldNoLocationKeys() throws {
        let json = String(decoding: try JSONEncoder().encode(row("a")), as: UTF8.self)
        for key in ["latitude", "longitude", "lat", "lon", "location", "coordinate"] {
            XCTAssertFalse(json.contains("\"\(key)\""), key)
        }
    }

    func testRowsHoldOnlyTheFieldsTheAnalysisUses() throws {
        var record = LibraryAnalysisRecord(id: "a", modified: Date(timeIntervalSince1970: 1_000), pipeline: 2)
        record.topic = "code"
        let object = try JSONSerialization.jsonObject(with: JSONEncoder().encode(record)) as? [String: Any]
        XCTAssertEqual(Set((object ?? [:]).keys), ["i", "m", "p", "u", "s", "l", "t"], "no face or OCR token keys")
    }

    func testAnalysisLogIsExcludedFromBackup() async throws {
        let store = LibraryAnalysisStore(directory: directory)
        try await store.append([row("a")])
        let values = try file.resourceValues(forKeys: [.isExcludedFromBackupKey])
        XCTAssertEqual(values.isExcludedFromBackup, true)
    }

    func testOlderVersionIsDeletedWithoutABackup() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try Data("{\"format\":\"tidybyte.organize.analysis\",\"version\":0}\n{\"i\":\"a\",\"f\":3}\n".utf8).write(to: file)

        let store = LibraryAnalysisStore(directory: directory)
        try await store.load()
        let isEmpty = await store.records.isEmpty
        XCTAssertTrue(isEmpty)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.appendingPathExtension("bak").path))
        XCTAssertFalse(try String(contentsOf: file, encoding: .utf8).contains("\"f\""))
    }

    func testAFailedReadIsRetriedAndNeverTreatedAsEmpty() async throws {
        // A directory where the file should be cannot be read as a file.
        try FileManager.default.createDirectory(at: file, withIntermediateDirectories: true)
        let store = LibraryAnalysisStore(directory: directory)

        var firstFailed = false
        do { try await store.load() } catch { firstFailed = true }
        XCTAssertTrue(firstFailed, "the first read fails")

        var secondFailed = false
        do { try await store.load() } catch { secondFailed = true }
        XCTAssertTrue(secondFailed, "a later call reads again instead of reporting an empty library")
    }
}
