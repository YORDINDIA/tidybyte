import XCTest
@testable import MacOSCleanerCore

final class VisualSimilarityPreviewTests: XCTestCase {
    func testPreviewThresholdsAreMonotoneAndBalancedMatchesExistingPolicy() {
        XCTAssertEqual(VisualPreviewSensitivity.balanced.distanceLimit, VisualPreFilter.distanceThreshold)
        XCTAssertFalse(VisualPreviewSensitivity.conservative.accepts(distance: 0.44))
        XCTAssertTrue(VisualPreviewSensitivity.balanced.accepts(distance: 0.44))
        XCTAssertFalse(VisualPreviewSensitivity.balanced.accepts(distance: 0.52))
        XCTAssertTrue(VisualPreviewSensitivity.broad.accepts(distance: 0.52))
        XCTAssertFalse(VisualPreviewSensitivity.broad.accepts(distance: 0.57))
        for distance in stride(from: Float(0), through: 1, by: 0.005) {
            if VisualPreviewSensitivity.conservative.accepts(distance: distance) {
                XCTAssertTrue(VisualPreviewSensitivity.balanced.accepts(distance: distance))
            }
            if VisualPreviewSensitivity.balanced.accepts(distance: distance) {
                XCTAssertTrue(VisualPreviewSensitivity.broad.accepts(distance: distance))
            }
        }
    }

    func testPreviewRejectsInvalidDistancesAndUsesFixedWorkBounds() {
        for preset in VisualPreviewSensitivity.allCases {
            for bad in [-Float.infinity, Float.infinity, Float.nan, -1] {
                XCTAssertFalse(preset.accepts(distance: bad))
            }
        }
        XCTAssertEqual(VisualSimilarityPreview.photoLimit, 250)
        XCTAssertEqual(VisualSimilarityPreview.resultLimit, 40)
    }

    func testUnusablePhotoInputsAreNotReportedAsNoMatches() async throws {
        let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: false)
        defer { try? FileManager.default.removeItem(at: root) }

        let corruptURL = root.appendingPathComponent("corrupt.png")
        try Data("not an image".utf8).write(to: corruptURL)
        var corrupt = ReviewItem(id: "corrupt", source: .file(corruptURL), name: "corrupt.png", kind: .image, bytes: 12)
        corrupt.identity = try ReviewSafety.identity(at: corruptURL)
        let missingURL = root.appendingPathComponent("missing.png")
        var missing = ReviewItem(id: "missing", source: .file(missingURL), name: "missing.png", kind: .image, bytes: 12)
        missing.identity = corrupt.identity // Simulates a file that disappeared after scanning.

        let result = try await VisualSimilarityPreview().analyze(
            items: [corrupt, missing], approvedRoots: [root], photos: PhotoLibraryService(), sensitivity: .balanced)
        guard case .insufficientPhotos = result else {
            return XCTFail("Unreadable and missing local photos must not produce a successful no-match result")
        }
    }

    func testBroadPreviewPairHasNoCleanupGroupOrKeeperState() {
        let exact = AnalysisGroup(tool: .duplicates, memberIDs: ["keeper", "duplicate"], bestID: "keeper", explanation: "")
        let proposed = Set(["keeper", "duplicate", "preview"])
        let preview = VisualPreviewPair(leftID: "keeper", rightID: "preview")
        XCTAssertTrue(VisualPreviewSensitivity.broad.accepts(distance: 0.52))
        XCTAssertEqual(preview.id, ["keeper", "preview"])
        XCTAssertEqual(MediaAnalysisService.autoCleanSelection(for: [exact]), ["duplicate"])
        XCTAssertEqual(MediaAnalysisService.safeSelection(proposed, groups: [exact]), ["duplicate", "preview"])
    }
}
