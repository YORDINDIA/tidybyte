import XCTest
@testable import Tidybyte

private func makeGroup(_ key: String, dismissedAt: Int? = nil, excluded: [String] = []) -> OrganizeGroup {
    OrganizeGroup(id: UUID(), kind: .trip, key: key, title: "Trip", titleIsUserEdited: false,
                  memberIds: ["a", "b"], excludedIds: excluded, albumIds: ["album-1"],
                  dismissedAtCount: dismissedAt, lastSeen: Date(timeIntervalSince1970: 1_000))
}

final class OrganizeRegistryTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory.appending(path: "registry-tests-\(UUID().uuidString)", directoryHint: .isDirectory)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }


    func testRoundTripSurvivesReopening() async throws {
        let registry = OrganizeRegistry(directory: directory)
        let entry = makeGroup("trip.paris")
        try await registry.update {
            $0.groups = [entry]
            $0.createdAlbumIds = ["album-1"]
            $0.folderId = "folder-1"
        }
        let reopened = OrganizeRegistry(directory: directory)
        let document = await reopened.document
        XCTAssertEqual(document.groups, [entry])
        XCTAssertEqual(document.createdAlbumIds, ["album-1"])
        XCTAssertEqual(document.folderId, "folder-1")
        let isReadOnly = await reopened.isReadOnly
        XCTAssertFalse(isReadOnly)
    }

    func testExclusionsPersistAcrossLaunches() async throws {
        let registry = OrganizeRegistry(directory: directory)
        try await registry.update { $0.groups = [makeGroup("trip.paris", excluded: ["x", "y"])] }
        let reopened = OrganizeRegistry(directory: directory)
        let excluded = await reopened.document.groups.first?.excludedIds
        XCTAssertEqual(excluded, ["x", "y"])
    }

    func testNewerVersionIsReadOnlyAndNeverOverwritten() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "registry.json")
        let future = Data(#"{"version": 2, "entries": {"shape": "from a later app"}}"#.utf8)
        try future.write(to: file)

        let registry = OrganizeRegistry(directory: directory)
        let isReadOnly = await registry.isReadOnly
        XCTAssertTrue(isReadOnly)
        do {
            try await registry.update { $0.groups = [makeGroup("trip.paris")] }
            XCTFail("A read-only registry must not save")
        } catch {
            XCTAssertEqual(error as? OrganizeStoreError, .readOnly)
        }
        XCTAssertEqual(try Data(contentsOf: file), future)
        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path + ".bak"))
    }

    func testCorruptFileIsBackedUpAndTheRegistryStartsEmpty() async throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let file = directory.appending(path: "registry.json")
        let garbage = Data("not json at all".utf8)
        try garbage.write(to: file)

        let registry = OrganizeRegistry(directory: directory)
        let document = await registry.document
        XCTAssertEqual(document, OrganizeRegistryDocument())
        XCTAssertEqual(try Data(contentsOf: file.appendingPathExtension("bak")), garbage)
    }

    func testFailedSaveLeavesTheStateUnchanged() async throws {
        struct DiskFull: Error {}
        let registry = OrganizeRegistry(directory: directory, write: { _, _ in throw DiskFull() })
        do {
            try await registry.update { $0.groups = [makeGroup("trip.paris")] }
            XCTFail("The save should have thrown")
        } catch {
            XCTAssertTrue(error is DiskFull)
        }
        let groups = await registry.document.groups
        XCTAssertEqual(groups, [])
    }

    func testDismissedGroupReturnsOnlyAfterItGrowsByHalf() {
        let dismissed = makeGroup("trip.paris", dismissedAt: 10)
        XCTAssertTrue(OrganizeRegistry.staysDismissed(dismissed, currentCount: 10))
        XCTAssertTrue(OrganizeRegistry.staysDismissed(dismissed, currentCount: 14))
        XCTAssertFalse(OrganizeRegistry.staysDismissed(dismissed, currentCount: 15))
        XCTAssertFalse(OrganizeRegistry.staysDismissed(dismissed, currentCount: 40))
    }

    func testGroupNotDismissedAndDismissedFromZeroEdges() {
        XCTAssertFalse(OrganizeRegistry.staysDismissed(makeGroup("trip.a"), currentCount: 0))
        let fromZero = makeGroup("trip.b", dismissedAt: 0)
        XCTAssertTrue(OrganizeRegistry.staysDismissed(fromZero, currentCount: 0))
        XCTAssertFalse(OrganizeRegistry.staysDismissed(fromZero, currentCount: 1))
    }
}
