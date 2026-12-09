import Foundation
import MacOSCleanerCore
import Synchronization
import XCTest

final class SlaneToolServiceTests: XCTestCase {
    func testReportsUseInjectedHomeAndKnownToolScanModes() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("slane-tools-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let caches = root.appendingPathComponent("Library/Caches", isDirectory: true)
        try FileManager.default.createDirectory(at: caches, withIntermediateDirectories: true)
        try Data("cache".utf8).write(to: caches.appendingPathComponent("item.dat"))

        let service = SlaneToolService(home: root)
        let report = await service.report(for: .systemData)

        XCTAssertEqual(report.tool, .systemData)
        XCTAssertTrue(report.items.contains { $0.title == "Developer caches" })
        XCTAssertEqual(SlaneTool.systemData.scanMode, .deepSystem)
        XCTAssertEqual(SlaneTool.cloudCleanup.scanMode, .cloudStorage)
    }

    func testPermanentRemovalRemovesSelectedFile() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("slane-erase-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("remove-me.txt")
        try Data("remove".utf8).write(to: file)

        let service = SlaneToolService(home: root)
        let selection = await service.preparePermanentRemoval(urls: [file])
        XCTAssertEqual(selection.targets.map(\.url), [file])
        XCTAssertEqual(selection.targets.map(\.isDirectory), [false])
        let results = await service.removePermanently(selection: selection)

        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertEqual(results.map(\.status), [.removed])
    }

    func testPermanentRemovalRefusesDirectoriesWithProtectedDescendants() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("slane-protected-\(UUID().uuidString)", isDirectory: true)
        let folder = root.appendingPathComponent("folder", isDirectory: true)
        try FileManager.default.createDirectory(at: folder.appendingPathComponent(".ssh"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let service = SlaneToolService(home: root)
        let selection = await service.preparePermanentRemoval(urls: [folder])
        XCTAssertEqual(selection.targets.map(\.isDirectory), [true])
        let results = await service.removePermanently(selection: selection)

        XCTAssertTrue(FileManager.default.fileExists(atPath: folder.path))
        XCTAssertEqual(results.map(\.status), [.refused])
    }

    func testShredderSubmitsOnlySelectedFoldersWithoutProjectArchives() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let layouts = ["Notes", "App.xcarchive", "Build/Products/Test.xcarchive", "Build/Products/Release"]
        let folders = try layouts.enumerated().map { index, layout in
            let directory = root.appendingPathComponent("Selection-\(index)", isDirectory: true)
            try FileManager.default.createDirectory(at: directory.appendingPathComponent(layout),
                                                    withIntermediateDirectories: true)
            return directory
        }
        let allowed = Set([folders[0], folders[3]])
        var subsets: [[URL]] = [[]]
        for folder in folders { subsets += subsets.map { $0 + [folder] } }
        for subset in subsets {
            for selection in [subset, Array(subset.reversed())] {
                let recorder = RemovalRequests()
                let service = SlaneToolService(fileManager: RecordingFileManager(recorder: recorder), home: root)
                let review = await service.preparePermanentRemoval(urls: selection)
                let results = await service.removePermanently(selection: review)
                XCTAssertEqual(results.map(\.url), selection)
                XCTAssertEqual(results.map(\.status), selection.map { allowed.contains($0) ? .removed : .refused })
                XCTAssertEqual(recorder.urls.withLock { $0 }, selection.filter(allowed.contains))
            }
        }
    }

    func testPermanentRemovalReportsMixedResultsWithoutDeletingChangedItems() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let removed = root.appendingPathComponent("removed.txt")
        let changed = root.appendingPathComponent("changed.txt")
        let missing = root.appendingPathComponent("missing.txt")
        let blocked = root.appendingPathComponent("selected-folder", isDirectory: true)
        let failed = root.appendingPathComponent("failed.txt")
        let unselected = root.appendingPathComponent("unselected.txt")
        for file in [removed, changed, missing, failed, unselected] {
            try Data("fixture".utf8).write(to: file)
        }
        let nested = blocked.appendingPathComponent("nested", isDirectory: true)
        try FileManager.default.createDirectory(at: nested, withIntermediateDirectories: true)
        let recorder = RemovalRequests()
        let manager = RecordingFileManager(recorder: recorder, failOn: failed, recordsOnly: false)
        let service = SlaneToolService(fileManager: manager, home: root)
        let urls = [removed, blocked, missing, changed, failed]
        let selection = await service.preparePermanentRemoval(urls: urls)
        XCTAssertEqual(selection.targets.map(\.url), urls)
        XCTAssertEqual(selection.targets.map(\.isDirectory), [false, true, false, false, false])

        // The reviewed selection is fixed. Replace one object, and make another disappear.
        let old = root.appendingPathComponent("previous-object.txt")
        try FileManager.default.moveItem(at: changed, to: old)
        try Data("replacement".utf8).write(to: changed)
        try FileManager.default.removeItem(at: missing)
        // A new protected grandchild must be re-audited even if the selected folder's identity is unchanged.
        try FileManager.default.createDirectory(at: nested.appendingPathComponent(".ssh"), withIntermediateDirectories: true)

        let results = await service.removePermanently(selection: selection)

        XCTAssertEqual(results.map(\.url), urls)
        XCTAssertEqual(results.map(\.status), [.removed, .refused, .unavailable, .changed, .failed])
        XCTAssertEqual(recorder.urls.withLock { $0 }, [removed, failed])
        XCTAssertFalse(FileManager.default.fileExists(atPath: removed.path))
        for file in [blocked, changed, failed, unselected, old] {
            XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
        }
    }

    func testPermanentFolderRemovalReportsIncompleteAfterDeletingAChild() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let folder = root.appendingPathComponent("selected-folder", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let removedChild = folder.appendingPathComponent("first.txt")
        let remainingChild = folder.appendingPathComponent("second.txt")
        for file in [removedChild, remainingChild] {
            try Data("fixture".utf8).write(to: file)
        }
        let recorder = RemovalRequests()
        let manager = RecordingFileManager(recorder: recorder, failOn: folder, removeBeforeFailure: removedChild)
        let service = SlaneToolService(fileManager: manager, home: root)
        let selection = await service.preparePermanentRemoval(urls: [folder])

        let outcomes = await service.removePermanently(selection: selection)

        XCTAssertEqual(outcomes.map(\.status), [.folderRemovalIncomplete])
        XCTAssertEqual(recorder.urls.withLock { $0 }, [folder])
        XCTAssertFalse(FileManager.default.fileExists(atPath: removedChild.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: remainingChild.path))
    }

    func testPermanentRemovalDoesNotSubstituteFilesThatAppearAfterPreview() async throws {
        let root = try TestFixtures.makeTemporaryDirectory()
        defer { try? FileManager.default.removeItem(at: root) }
        let file = root.appendingPathComponent("new.txt")
        let service = SlaneToolService(home: root)
        let review = await service.preparePermanentRemoval(urls: [file])
        try Data("new content".utf8).write(to: file)

        let results = await service.removePermanently(selection: review)

        XCTAssertEqual(results.map(\.status), [.unavailable])
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
    }

    func testCloudReportUsesProviderNativeOffloadCopy() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("slane-cloud-\(UUID().uuidString)", isDirectory: true)
        let provider = root.appendingPathComponent("Library/CloudStorage/Dropbox", isDirectory: true)
        try FileManager.default.createDirectory(at: provider, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        let report = await SlaneToolService(home: root).report(for: .cloudCleanup)

        XCTAssertEqual(
            report.items.first?.detail,
            "Review files already stored with this provider and use its native controls to make them online-only."
        )
        XCTAssertTrue(report.summary.contains("provider-native"))
    }

    func testMalwareReportIncludesDownloadedAppBundles() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("slane-malware-\(UUID().uuidString)", isDirectory: true)
        let app = root.appendingPathComponent("Downloads/Example.app", isDirectory: true)
        try FileManager.default.createDirectory(at: app.appendingPathComponent("Contents"), withIntermediateDirectories: true)
        try Data("{}".utf8).write(to: app.appendingPathComponent("Contents/Info.plist"))
        defer { try? FileManager.default.removeItem(at: root) }

        let report = await SlaneToolService(home: root).report(for: .malwareRemoval)

        XCTAssertTrue(report.items.contains { $0.id.hasSuffix("/Downloads/Example.app") })
    }
}

/// Records the policy-approved requests without removing the fixture folders.
private final class RemovalRequests: Sendable {
    let urls = Mutex<[URL]>([])
}

private final class RecordingFileManager: FileManager {
    private let recorder: RemovalRequests
    private let failOn: URL?
    private let removeBeforeFailure: URL?
    private let recordsOnly: Bool

    init(
        recorder: RemovalRequests,
        failOn: URL? = nil,
        removeBeforeFailure: URL? = nil,
        recordsOnly: Bool = true
    ) {
        self.recorder = recorder
        self.failOn = failOn
        self.removeBeforeFailure = removeBeforeFailure
        self.recordsOnly = recordsOnly
        super.init()
    }

    override func removeItem(at url: URL) throws {
        recorder.urls.withLock { $0.append(url) }
        if url == failOn {
            if let removeBeforeFailure { try super.removeItem(at: removeBeforeFailure) }
            throw CocoaError(.fileWriteNoPermission)
        }
        if !recordsOnly { try super.removeItem(at: url) }
    }
}
