import XCTest
@testable import Tidybyte

/// The header-only checkpoint read, and the coalesced selection save: a header
/// read answers like a full read for everything but the payload, and a burst of
/// selection changes leaves the same file one change would.
@MainActor
final class SavedScanHeaderTests: XCTestCase {
    private var originalDirectory: URL!
    private var originalEnabled = false
    private var originalTrust: (() -> Bool)!
    private var originalCanPersist: (() -> Bool)!

    override func setUp() async throws {
        try await super.setUp()
        originalDirectory = SavedScanStore.directory
        originalEnabled = SavedScanStore.isEnabled
        originalTrust = SavedScanStore.canTrustLibrary
        originalCanPersist = SavedScanStore.canPersistScan
        SavedScanStore.directory = URL.temporaryDirectory.appending(path: "SavedScanHeaderTests-\(UUID().uuidString)")
        SavedScanStore.isEnabled = true
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.canPersistScan = { true }
    }

    override func tearDown() async throws {
        SavedScanStore.removeAll()
        await SavedScanStore.flush()
        SavedScanStore.directory = originalDirectory
        SavedScanStore.isEnabled = originalEnabled
        SavedScanStore.canTrustLibrary = originalTrust
        SavedScanStore.canPersistScan = originalCanPersist
        try await super.tearDown()
    }

    private struct Payload: Codable, Equatable, Sendable {
        let ids: [String]
    }

    private func save(
        _ payload: Payload = Payload(ids: ["a", "b"]), name: String = "progress", stamp: String = "medium",
        phase: String = "analyze", cursor: Int = 3, runID: UUID = UUID(), startedAt: Date = Date(timeIntervalSince1970: 100),
        scope: SavedScanStore.ScanScope = .full
    ) {
        SavedScanStore.saveCheckpoint(
            payload, name: name, stamp: stamp, phase: phase, cursor: cursor,
            processedCount: cursor, totalCount: 10, progress: 0.3, libraryEpoch: 7,
            scope: scope, runID: runID, startedAt: startedAt
        )
    }

    private func writeRaw(_ json: String, file: String) throws {
        try FileManager.default.createDirectory(at: SavedScanStore.directory, withIntermediateDirectories: true)
        try Data(json.utf8).write(to: SavedScanStore.directory.appending(path: file))
    }

    // MARK: - Header read

    func testHeaderEqualsTheFullReadsHeaderFields() async throws {
        let runID = UUID()
        save(runID: runID, scope: .limited)
        await SavedScanStore.flush()

        let fullRead = await SavedScanStore.loadCheckpoint(Payload.self, name: "progress", stamp: "medium")
        let headerRead = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        let full = try XCTUnwrap(fullRead)
        let header = try XCTUnwrap(headerRead)
        XCTAssertEqual(header.runID, full.runID)
        XCTAssertEqual(header.runID, runID)
        XCTAssertEqual(header.startedAt, full.startedAt)
        XCTAssertEqual(header.updatedAt, full.updatedAt)
        XCTAssertEqual(header.stamp, full.stamp)
        XCTAssertEqual(header.phase, full.phase)
        XCTAssertEqual(header.cursor, full.cursor)
        XCTAssertEqual(header.processedCount, full.processedCount)
        XCTAssertEqual(header.totalCount, full.totalCount)
        XCTAssertEqual(header.progress, full.progress)
        XCTAssertEqual(header.libraryEpoch, full.libraryEpoch)
        XCTAssertEqual(header.scope, full.scope)
        XCTAssertEqual(header.phase, "analyze")
        XCTAssertEqual(header.cursor, 3)
        XCTAssertEqual(header.libraryEpoch, 7)
        XCTAssertEqual(header.scope, .limited)
    }

    /// A save made just before the read is on the same queue, so the read sees it.
    func testHeaderReadSeesASaveMadeBeforeItWithoutAFlush() async {
        save(phase: "window")
        let header = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        XCTAssertEqual(header?.phase, "window")
    }

    func testAnotherStampMissingFileAndTheStoreBeingOffReturnNil() async {
        let none = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        XCTAssertNil(none, "no file")

        save()
        await SavedScanStore.flush()
        let wrongStamp = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "high")
        XCTAssertNil(wrongStamp)
        let noStamp = await SavedScanStore.loadCheckpointHeader(name: "progress")
        XCTAssertNil(noStamp, "the default stamp is empty, like loadCheckpoint")
        let sameStamp = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        XCTAssertNotNil(sameStamp)

        SavedScanStore.isEnabled = false
        let off = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        XCTAssertNil(off)
    }

    func testHeaderAnswersLikeTheFullReadAfterClearsAndLateSaves() async {
        let run = UUID()
        let started = Date(timeIntervalSinceNow: -1)
        save(runID: run, startedAt: started)
        await SavedScanStore.flush()

        SavedScanStore.removeCheckpoint(name: "progress")
        // A callback already in flight when the scan was cleared.
        save(runID: run, startedAt: started)
        await SavedScanStore.flush()
        var header = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        var full = await SavedScanStore.loadCheckpoint(Payload.self, name: "progress", stamp: "medium")
        XCTAssertNil(header)
        XCTAssertNil(full)

        // A run that starts after the clear is allowed to write again.
        let newRun = UUID()
        save(runID: newRun, startedAt: Date(timeIntervalSinceNow: 1))
        await SavedScanStore.flush()
        header = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        full = await SavedScanStore.loadCheckpoint(Payload.self, name: "progress", stamp: "medium")
        XCTAssertEqual(header?.runID, newRun)
        XCTAssertEqual(full?.runID, newRun)

        SavedScanStore.removeAll()
        // The same late callback of a run that started before the clear.
        save(runID: newRun, startedAt: started)
        await SavedScanStore.flush()
        header = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        full = await SavedScanStore.loadCheckpoint(Payload.self, name: "progress", stamp: "medium")
        XCTAssertNil(header, "Clear Saved Scans removed it, and the late save of that run is rejected")
        XCTAssertNil(full)
    }

    func testAnOlderRunsLateSaveDoesNotChangeTheHeader() async {
        let oldRun = UUID(), newRun = UUID()
        save(phase: "analyze", runID: oldRun, startedAt: Date(timeIntervalSince1970: 100))
        save(phase: "window", runID: newRun, startedAt: Date(timeIntervalSince1970: 200))
        save(phase: "analyze", runID: oldRun, startedAt: Date(timeIntervalSince1970: 100))
        let header = await SavedScanStore.loadCheckpointHeader(name: "progress", stamp: "medium")
        XCTAssertEqual(header?.runID, newRun)
        XCTAssertEqual(header?.phase, "window")
    }

    // MARK: - File formats

    private func checkpointJSON(version: Int = 1, scope: String? = "limited", payload: String = #"{"anything":[1,2,3],"nested":{"a":"b"}}"#) -> String {
        let scopeField = scope.map { #","scope":"\#($0)""# } ?? ""
        return #"{"version":\#(version),"checkpoint":{"runID":"E621E1F8-C36C-495A-93FC-0C247A3E6E5F","startedAt":100,"updatedAt":200,"#
            + #""stamp":"s","phase":"window","cursor":3,"processedCount":3,"totalCount":10,"progress":0.5,"libraryEpoch":7\#(scopeField),"#
            + #""payload":\#(payload)}}"#
    }

    /// A file written by an earlier build, with a payload this build knows
    /// nothing about, still has a readable header.
    func testAnOldFileWithAnyPayloadShapeHasAHeader() async throws {
        try writeRaw(checkpointJSON(), file: "old.progress.json")
        let header = await SavedScanStore.loadCheckpointHeader(name: "old", stamp: "s")
        XCTAssertEqual(header?.runID, UUID(uuidString: "E621E1F8-C36C-495A-93FC-0C247A3E6E5F"))
        XCTAssertEqual(header?.startedAt, Date(timeIntervalSinceReferenceDate: 100))
        XCTAssertEqual(header?.updatedAt, Date(timeIntervalSinceReferenceDate: 200))
        XCTAssertEqual(header?.phase, "window")
        XCTAssertEqual(header?.cursor, 3)
        XCTAssertEqual(header?.processedCount, 3)
        XCTAssertEqual(header?.totalCount, 10)
        XCTAssertEqual(header?.progress, 0.5)
        XCTAssertEqual(header?.libraryEpoch, 7)
        XCTAssertEqual(header?.scope, .limited)
    }

    /// The same file in the shape a tool writes still reads in full: the payload
    /// key is not disturbed by the header type.
    func testTheFullReadStillDecodesAFileWhosePayloadMatches() async throws {
        try writeRaw(checkpointJSON(payload: #"{"ids":["a","b"]}"#), file: "old.progress.json")
        let full = await SavedScanStore.loadCheckpoint(Payload.self, name: "old", stamp: "s")
        XCTAssertEqual(full?.payload, Payload(ids: ["a", "b"]))
        XCTAssertEqual(full?.phase, "window")
    }

    func testAFileWithoutAScopeOrAnotherVersionOrGarbageHasNoHeaderLikeTheFullRead() async throws {
        let matching = #"{"ids":["a"]}"#
        try writeRaw(checkpointJSON(scope: nil, payload: matching), file: "noscope.progress.json")
        try writeRaw(checkpointJSON(version: 0, payload: matching), file: "v0.progress.json")
        try writeRaw(checkpointJSON(scope: "future", payload: matching), file: "futurescope.progress.json")
        try writeRaw("not json", file: "garbage.progress.json")
        for name in ["noscope", "v0", "futurescope", "garbage"] {
            let header = await SavedScanStore.loadCheckpointHeader(name: name, stamp: "s")
            let full = await SavedScanStore.loadCheckpoint(Payload.self, name: name, stamp: "s")
            XCTAssertNil(header, name)
            XCTAssertNil(full, name)
        }
    }

    /// The one documented difference: an unreadable payload does not hide the
    /// header. A caller that needs the payload reads it next and gets nil there.
    func testAnUnreadablePayloadStillHasAHeaderAndNoFullRead() async throws {
        try writeRaw(checkpointJSON(payload: #"{"ids":"not an array"}"#), file: "bad.progress.json")
        let header = await SavedScanStore.loadCheckpointHeader(name: "bad", stamp: "s")
        let full = await SavedScanStore.loadCheckpoint(Payload.self, name: "bad", stamp: "s")
        XCTAssertEqual(header?.phase, "window")
        XCTAssertNil(full)
    }

    // MARK: - Selection

    private struct RawSelection: Decodable {
        let version: Int
        let stamp: String
        let payload: [String]
    }

    private func rawSelection(_ name: String) throws -> RawSelection? {
        let file = SavedScanStore.directory.appending(path: "\(name).selection.json")
        guard let data = try? Data(contentsOf: file) else { return nil }
        return try JSONDecoder().decode(RawSelection.self, from: data)
    }

    /// The file is what `save(ids.sorted(), name:)` wrote: the format version, an
    /// empty stamp and the ids in sorted order.
    func testSelectionFileIsASortedArrayInTheSavedScanEnvelope() async throws {
        SavedScanStore.saveSelection(["b", "c", "a", "B"], name: "tool")
        await SavedScanStore.flush()
        let raw = try XCTUnwrap(rawSelection("tool"))
        XCTAssertEqual(raw.version, SavedScanStore.formatVersion)
        XCTAssertEqual(raw.stamp, "")
        XCTAssertEqual(raw.payload, ["B", "a", "b", "c"])
        let viaLoad = await SavedScanStore.load([String].self, name: "tool.selection")
        XCTAssertEqual(viaLoad?.payload, ["B", "a", "b", "c"])
        let picks = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(picks, ["a", "b", "c", "B"])
    }

    func testAnEmptySelectionIsWrittenAsAnEmptyList() async throws {
        SavedScanStore.saveSelection(["a"], name: "tool")
        SavedScanStore.saveSelection([], name: "tool")
        await SavedScanStore.flush()
        XCTAssertEqual(try rawSelection("tool")?.payload, [])
        let picks = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(picks, [])
    }

    func testABurstOfSelectionChangesLeavesTheLastOne() async throws {
        var ids = Set<String>()
        for index in 0..<500 {
            ids.insert(String(format: "id%04d", index))
            if index % 7 == 0 { ids.remove(String(format: "id%04d", index / 2)) }
            SavedScanStore.saveSelection(ids, name: "tool")
        }
        let afterBurst = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(afterBurst, ids, "a read queued after the saves sees the last of them")
        await SavedScanStore.flush()
        XCTAssertEqual(try rawSelection("tool")?.payload, ids.sorted())
    }

    func testSelectionsOfDifferentToolsDoNotReplaceEachOther() async throws {
        SavedScanStore.saveSelection(["a"], name: "first")
        SavedScanStore.saveSelection(["b"], name: "second")
        SavedScanStore.saveSelection(["c"], name: "first")
        await SavedScanStore.flush()
        XCTAssertEqual(try rawSelection("first")?.payload, ["c"])
        XCTAssertEqual(try rawSelection("second")?.payload, ["b"])
    }

    /// A save queued after Clear Saved Scans must survive it, and a save queued
    /// before it must not come back.
    func testSelectionSavesKeepTheirOrderAroundAClear() async throws {
        SavedScanStore.saveSelection(["before"], name: "tool")
        SavedScanStore.removeAll()
        SavedScanStore.saveSelection(["after"], name: "tool")
        await SavedScanStore.flush()
        XCTAssertEqual(try rawSelection("tool")?.payload, ["after"])

        SavedScanStore.saveSelection(["one"], name: "tool")
        SavedScanStore.saveSelection(["two"], name: "tool")
        SavedScanStore.removeAll()
        await SavedScanStore.flush()
        XCTAssertNil(try rawSelection("tool"))
        let picks = await SavedScanStore.selection(name: "tool")
        XCTAssertEqual(picks, [])
    }

    func testSelectionIsNotSavedWhenTheLibraryCannotBeTrustedOrTheStoreIsOff() async throws {
        SavedScanStore.canTrustLibrary = { false }
        SavedScanStore.saveSelection(["a"], name: "limited")
        SavedScanStore.canTrustLibrary = { true }
        SavedScanStore.isEnabled = false
        SavedScanStore.saveSelection(["a"], name: "off")
        SavedScanStore.isEnabled = true
        await SavedScanStore.flush()
        XCTAssertNil(try rawSelection("limited"))
        XCTAssertNil(try rawSelection("off"))
    }

    func testALargeSelectionRoundTripsSorted() async throws {
        let ids = Set((0..<25_000).map { "id-\(($0 * 7_919) % 25_000)" })
        SavedScanStore.saveSelection(ids, name: "big")
        let picks = await SavedScanStore.selection(name: "big")
        XCTAssertEqual(picks, ids)
        XCTAssertEqual(try rawSelection("big")?.payload, ids.sorted())
    }
}
