import Darwin
import Foundation
import XCTest
@testable import MacOSCleanerCore

/// Regression tests for the PR #26 Core review comments.
final class MacCoreReviewFixTests: XCTestCase {
    private let root = FileManager.default.temporaryDirectory
        .appendingPathComponent("tidybyte-pr26-\(UUID().uuidString)", isDirectory: true)

    override func setUpWithError() throws {
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: root)
    }

    private func makeFolder(_ relative: String) throws -> URL {
        let folder = root.appendingPathComponent(relative, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    private func setPermissions(_ mode: Int, at url: URL) throws {
        try FileManager.default.setAttributes([.posixPermissions: mode], ofItemAtPath: url.path)
    }

    private func fileRecord(id: String, path: String, linkCount: Int) -> FileRecord {
        var record = TestFixtures.makeFileRecord(id: id, path: path, sizeBytes: 10)
        record.linkCount = linkCount
        return record
    }

    // MARK: - Credential walk: unreadable and oversized key files fail closed

    func testUnreadableKeyFileBlocksFolderTrash() throws {
        let folder = try makeFolder("bundle")
        let key = folder.appendingPathComponent("id.pem")
        try Data("-----BEGIN CERTIFICATE-----".utf8).write(to: key)
        try setPermissions(0o000, at: key)
        defer { try? setPermissions(0o644, at: key) }

        XCTAssertEqual(PathSafetyPolicy().firstProtectedDescendant(of: folder)?.lastPathComponent, "id.pem")
    }

    func testDescendantInspectionDistinguishesMissingRootsFromReadableEmptyResults() throws {
        let policy = PathSafetyPolicy()
        let parent = try makeFolder("inspection")
        for suffix in ["draft", "two levels/pages", "three/album/notes"] {
            let folder = parent.appendingPathComponent(suffix, isDirectory: true)
            XCTAssertEqual(policy.firstProtectedDescendant(of: folder), folder)
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            XCTAssertNil(policy.firstProtectedDescendant(of: folder))
            try Data("test fixture".utf8).write(to: folder.appendingPathComponent("notes.txt"))
            XCTAssertNil(policy.firstProtectedDescendant(of: folder))
        }
    }

    func testUnreadableChildFolderBlocksFolderTrash() throws {
        let folder = try makeFolder("locked")
        let inner = folder.appendingPathComponent("inner", isDirectory: true)
        try FileManager.default.createDirectory(at: inner, withIntermediateDirectories: true)
        try setPermissions(0o000, at: inner)
        defer { try? setPermissions(0o755, at: inner) }

        XCTAssertEqual(PathSafetyPolicy().firstProtectedDescendant(of: folder), folder,
                       "A folder that cannot be fully read must block the trash")
    }

    func testReadableCertificateWithoutPrivateKeyDoesNotBlock() throws {
        let folder = try makeFolder("certs")
        try Data("-----BEGIN CERTIFICATE-----\nMIIB\n".utf8).write(to: folder.appendingPathComponent("ca.pem"))
        XCTAssertNil(PathSafetyPolicy().firstProtectedDescendant(of: folder))
    }

    func testPrivateKeyMarkerAfterLongPreambleStillBlocks() throws {
        let folder = try makeFolder("deep")
        let key = folder.appendingPathComponent("server.pem")
        let preamble = Data(repeating: UInt8(ascii: "a"), count: 100_000)
        // Built at runtime so secret scanners do not flag a fixture header with no key material.
        try (preamble + Data(("-----BEGIN " + "PRIVATE KEY-----").utf8)).write(to: key)
        XCTAssertEqual(PathSafetyPolicy().firstProtectedDescendant(of: folder)?.lastPathComponent, "server.pem")
    }

    func testKeyFileOverInspectionLimitBlocks() throws {
        let folder = try makeFolder("big")
        let key = folder.appendingPathComponent("blob.key")
        try Data(repeating: UInt8(ascii: "x"), count: 4 * 1024 * 1024 + 1).write(to: key)
        XCTAssertEqual(PathSafetyPolicy().firstProtectedDescendant(of: folder)?.lastPathComponent, "blob.key")
    }

    // MARK: - Duplicate detection: hard links and change stamps

    func testHardLinksNeverBecomeDuplicateTargets() {
        // Enumerate every ordered group up to five copies, with both unknown and
        // single-link metadata and a hard-linked file in every possible position.
        let linkCounts: [Int?] = [nil, 1, 2]
        var groups: [[FileRecord]] = [[]]
        for depth in 1...5 {
            groups = groups.flatMap { prefix in
                linkCounts.map { count in
                    var record = fileRecord(id: String(depth), path: "/tmp/copy-\(depth)", linkCount: 1)
                    record.linkCount = count
                    return prefix + [record]
                }
            }
            for group in groups {
                let linked = group.filter { ($0.linkCount ?? 1) > 1 }
                let keeperID = (linked.first ?? group[0]).id
                let targets = group.filter { $0.id != keeperID && !linked.map(\.id).contains($0.id) }
                let result = DuplicateDetector.selectKeeper(sortedNewestFirst: group)
                XCTAssertEqual(result?.keeper.id, targets.isEmpty ? nil : keeperID)
                XCTAssertEqual(result?.duplicates.map(\.id) ?? [], targets.map(\.id))
            }
        }
    }

    func testChangeStampReportsInodeAndNanosecondChangeTime() throws {
        let file = root.appendingPathComponent("stamp.txt")
        try Data("x".utf8).write(to: file)
        let stamp = try XCTUnwrap(DuplicateDetector.changeStamp(of: file))
        XCTAssertGreaterThan(stamp.inode, 0)
        // Nanoseconds since 2020-01-01: a seconds-only value would be far smaller.
        XCTAssertGreaterThan(stamp.changedAtNanoseconds, 1_577_836_800_000_000_000)
        XCTAssertEqual(DuplicateDetector.changeStamp(of: file)?.changedAtNanoseconds, stamp.changedAtNanoseconds)
    }

    // MARK: - Log roots match the folder exactly

    func testLogRootMatchesOnlyTheLogFolderItselfAndItsDescendants() {
        let home = "/Users/tester"
        let roots = ["", home, home + "2", home + "/project", "/Volumes/work"]
        for root in roots {
            for library in ["Library", "library", "Library-copy"] {
                for folder in ["Logs", "logs", "Logs-backup", "Logsx"] {
                    for suffix in ["", "/entry", "/a/b/測試"] {
                        let path = "\(root)/\(library)/\(folder)\(suffix)"
                        let expected = (root.isEmpty || root == home) && library == "Library" && folder == "Logs"
                        XCTAssertEqual(CleanerRuleEngine.isMacOSLogPath(path, home: home), expected, path)
                    }
                }
            }
        }
    }

    // MARK: - Docker, credential names and permission paths

    func testDockerReasonMatchesOnlyTheContainerRoot() {
        for homePath in ["/Users/tester", "/Volumes/Media Archive/Users/José", "/Users/com.docker.docker"] {
            let home = URL(fileURLWithPath: homePath, isDirectory: true)
            let roots = [
                ("Library/Containers/com.docker.docker", true, true),
                ("Library/Containers/com.docker.docker.helper", false, false),
                ("Library/Containers/com.docker.docker/data", false, false),
                ("Library/Caches/com.docker.docker", false, false),
                ("Library/Developer/Xcode/Archives", false, true),
                (".bun", false, true)
            ]
            for (suffix, docker, reviewOnly) in roots {
                let path = home.appendingPathComponent(suffix).standardizedFileURL.path
                XCTAssertEqual(MoCleanScanner.isDockerContainerRoot(path), docker, path)
                XCTAssertEqual(MoCleanScanner.isReviewOnlyRoot(path, home: home), reviewOnly, path)
            }
        }
    }

    func testCredentialNamesAndFoldersAreRecognised() {
        let root = URL(fileURLWithPath: "/Fixture/Example Project", isDirectory: true)
        for folder in ["notes", "secret", "Credentials", "SECRETS", "credentials/sample"] {
            for separator in ["", "-", "_", " "] {
                for (left, right, sensitive) in [("API", "KEY", true), ("private", "key", true), ("book", "title", false)] {
                    let name = "mock-" + left + separator + right + ".txt"
                    let path = root.appendingPathComponent(folder).appendingPathComponent(name)
                    XCTAssertEqual(ContentExtractor.isCredentialLike(path), sensitive || folder != "notes", path.path)
                }
            }
        }
    }

    func testClosedFolderMatchIgnoresCase() {
        for folder in ["Containers", "Group Containers"] {
            let root = "/Fixture/Example/Library/" + folder
            for declared in [root, root.uppercased(), root.lowercased()] {
                for requested in [root, root.lowercased(), root.uppercased()] {
                    for (tail, inside) in [("", true), ("/demo", true), ("/demo/records", true), (" Copy", false)] {
                        let path = requested + tail
                        XCTAssertEqual(FullDiskAccess.isClosed(path, in: [declared]), inside, path)
                        XCTAssertFalse(FullDiskAccess.isClosed(path, in: []))
                    }
                }
            }
        }
    }

    // MARK: - Process output and descendants

    func testUndecodableProcessOutputKeepsTheValidBytes() {
        XCTAssertEqual(ProcessRunner.readableText(Data([0x41, 0xFF, 0x42])), "A\u{FFFD}B")
    }

    func testDescendantPIDsFindChildProcesses() throws {
        let shell = Process()
        shell.executableURL = URL(fileURLWithPath: "/bin/sh")
        shell.arguments = ["-c", "sleep 30 & sleep 30 & wait"]
        try shell.run()
        defer {
            for pid in ProcessRunner.descendantPIDs(of: shell.processIdentifier) { kill(pid, SIGKILL) }
            kill(shell.processIdentifier, SIGKILL)
        }

        var children: [pid_t] = []
        for _ in 0..<100 where children.count < 2 {
            Thread.sleep(forTimeInterval: 0.05)
            children = ProcessRunner.descendantPIDs(of: shell.processIdentifier)
        }
        XCTAssertGreaterThanOrEqual(children.count, 2, "Both sleep children must be found")
        XCTAssertFalse(children.contains(shell.processIdentifier))
    }

    func testTimeoutClosesPipesInheritedByEveryOwnedSleepingWorker() async throws {
        // Each wrapper reports its own finite sleep child. Both inherit the runner's pipes.
        // A surviving sleep keeps its pipe open; a naturally completed one prints a second line.
        let fixture = #"""
        for worker do
            (
                /bin/sleep 12 &
                child=$!
                printf '%s %s\n' "$worker" "$child"
                if wait "$child"; then printf 'finished %s\n' "$worker"; fi
            ) &
        done
        wait
        """#
        for count in 1...3 {
            let workers = (1...count).map { "worker-\($0)" }
            let result = await ProcessRunner.run(
                URL(fileURLWithPath: "/bin/sh"), arguments: ["-c", fixture, "fixture"] + workers, timeout: 2
            )
            XCTAssertEqual(result.exitCode, 124)
            XCTAssertFalse(result.truncated, "All inherited pipes should reach EOF")
            let lines = result.stdout.split(separator: "\n").map { $0.split(separator: " ") }
            XCTAssertEqual(lines.compactMap(\.first).map(String.init).sorted(), workers)
            let children = try lines.map { line -> pid_t in
                XCTAssertEqual(line.count, 2)
                return try XCTUnwrap(line.last.flatMap { pid_t($0) })
            }
            XCTAssertTrue(children.allSatisfy { $0 > 0 })
            XCTAssertEqual(Set(children).count, count)
        }
    }

    // MARK: - Finder tags and owner identity

    func testFinderTagRewritesPreserveLabelsAndContentsOfIndependentFiles() throws {
        let files = try ["one", "two", "three"].map { folder in
            let url = try makeFolder(folder).resolvingSymlinksInPath().appendingPathComponent("item.txt")
            try Data(folder.utf8).write(to: url)
            return url
        }
        let contents = try files.map { try Data(contentsOf: $0) }
        let labels = [[], ["Blue\n4", "Été"], ["Été", "Blue\n4"], ["Needs review"], []]
        var expected = Array(repeating: [String](), count: files.count)
        for file in files {
            XCTAssertEqual(try FinderTagHelper.read(from: file), [])
        }
        for (round, tags) in labels.enumerated() {
            for offset in files.indices {
                let selected = (offset + round) % files.count
                try FinderTagHelper.write(tags, to: files[selected])
                expected[selected] = tags
                XCTAssertEqual(try files.map { try FinderTagHelper.read(from: $0) }, expected)
                XCTAssertEqual(try files.map { try Data(contentsOf: $0) }, contents)
            }
        }
    }

    func testFinderTagWriteRefusesSymlinkedAncestor() throws {
        let real = try makeFolder("real")
        let file = real.appendingPathComponent("a.txt")
        try Data("x".utf8).write(to: file)
        let link = root.appendingPathComponent("link")
        try FileManager.default.createSymbolicLink(at: link, withDestinationURL: real)

        XCTAssertThrowsError(try FinderTagHelper.write(["Red"], to: link.appendingPathComponent("a.txt")))
        XCTAssertNoThrow(try FinderTagHelper.write(["Red"], to: file))
    }

    func testOwnerWithChangedStartTimeCountsAsExited() async throws {
        let child = Process()
        child.executableURL = URL(fileURLWithPath: "/bin/sleep")
        child.arguments = ["30"]
        try child.run()
        defer {
            if child.isRunning { child.terminate() }
            child.waitUntilExit()
        }
        let store = try SQLiteStore.inMemory()
        let pid = child.processIdentifier
        let start = try XCTUnwrap(SQLiteStore.processStartTime(of: pid))
        let offsets: [Int64?] = [nil, -1_000_000, -1, 0, 1, 1_000_000]
        var stale = 0
        for owner in [getpid(), pid] {
            for (index, delta) in offsets.enumerated() {
                var session = ScanSession(id: "owner-\(owner)-\(index)", startedAt: Date(), scanType: .selectedFolders,
                                          rootURLs: [], permissionsSnapshot: "", status: .running)
                session.ownerProcessID = owner
                session.ownerProcessStart = delta.map { start + $0 }
                let exited = owner == pid && delta != nil && delta != 0
                XCTAssertEqual(SQLiteStore.ownerHasExited(session), exited, session.id)
                if exited { stale += 1 }
                try await store.saveScanSession(session)
            }
        }
        let changed = try await store.failStaleRunningSessions(olderThan: .distantPast)
        let repeated = try await store.failStaleRunningSessions(olderThan: .distantPast)
        XCTAssertEqual(changed, stale)
        XCTAssertEqual(repeated, 0)
    }

    // MARK: - JSON integer widths

    func testSanitizerKeepsEveryIntegerWidth() throws {
        let value: [String: Any] = ["i8": Int8(-5), "u16": UInt16(7), "u64": UInt64.max, "i64": Int64.min]
        let text = try XCTUnwrap(String(data: XCTUnwrap(JSONSanitizing.data(value)), encoding: .utf8))
        XCTAssertTrue(text.contains("\"i8\":-5"))
        XCTAssertTrue(text.contains("\"u16\":7"))
        XCTAssertTrue(text.contains("\"u64\":18446744073709551615"))
        XCTAssertTrue(text.contains("\"i64\":-9223372036854775808"))
    }
}
