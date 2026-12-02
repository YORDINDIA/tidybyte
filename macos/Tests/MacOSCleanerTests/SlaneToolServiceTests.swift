import Foundation
import MacOSCleanerCore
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

        let result = await SlaneToolService(home: root).removePermanently(urls: [file])

        XCTAssertFalse(FileManager.default.fileExists(atPath: file.path))
        XCTAssertTrue(result.contains("1"))
    }

    func testPermanentRemovalRefusesDirectoriesWithProtectedDescendants() async throws {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("slane-protected-\(UUID().uuidString)", isDirectory: true)
        let folder = root.appendingPathComponent("folder", isDirectory: true)
        try FileManager.default.createDirectory(at: folder.appendingPathComponent(".ssh"), withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: root) }

        _ = await SlaneToolService(home: root).removePermanently(urls: [folder])

        XCTAssertTrue(FileManager.default.fileExists(atPath: folder.path))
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
