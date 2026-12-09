import Foundation
@testable import MacOSCleanerAppKit
@testable import MacOSCleanerCore
import XCTest

private actor ReviewAuditPhotos: PhotoMutationService {
    let folder: URL
    private(set) var replacements: [String] = []
    private(set) var deletions: [String] = []

    init(_ folder: URL) { self.folder = folder }

    func previewURL(for item: ReviewItem) async throws -> URL { folder.appendingPathComponent(item.name) }

    func localURLs(for item: ReviewItem) async throws -> [URL] {
        item.resources.map { folder.appendingPathComponent($0.name) }
    }

    func export(_ item: ReviewItem, to folder: URL) async throws -> [URL] { [] }

    func replace(_ item: ReviewItem, with url: URL, kind: MediaKind) async throws -> String {
        replacements.append(item.id)
        return "replacement-" + item.id
    }

    func delete(_ item: ReviewItem) async throws { deletions.append(item.id) }

    func delete(_ items: [ReviewItem]) async throws { deletions += items.map(\.id) }
}

final class ReviewExecutionAuditTests: XCTestCase {
    private static func item(_ id: String, live: Bool = true) -> ReviewItem {
        var item = ReviewItem(id: id, source: .photos(id), name: "still.jpg", kind: .image, bytes: 30)
        item.resources = [PhotoResource(name: "still.jpg", type: 1, uniformType: "public.jpeg", bytes: 10)]
        if live { item.resources.append(PhotoResource(name: "motion.mov", type: 9, uniformType: "public.movie", bytes: 20)) }
        return item
    }

    func testLiveConverterRejectsStillAndProcessesRepeatedAssetOnlyOnce() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: "LiveReviewAudit-" + UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        try Data("still".utf8).write(to: folder.appendingPathComponent("still.jpg"))
        let photos = ReviewAuditPhotos(folder)
        let store = try SQLiteStore.inMemory()
        let executor = ReviewExecutor(store: store, access: FolderAccess(store: store), photos: photos, trash: FixtureTrash())
        let ordinary = await executor.convertLivePhotoToStill(Self.item("ordinary", live: false))
        XCTAssertEqual(ordinary.state, .failed)
        let live = Self.item("live")
        var alias = live
        alias.id = "other-inventory-id"
        let batch = await executor.convertLivePhotosToStills([live, alias])
        XCTAssertEqual(batch.map(\.state), [.complete, .failed])
        let replacements = await photos.replacements
        let deletions = await photos.deletions
        XCTAssertEqual(replacements, ["live"])
        XCTAssertEqual(deletions, ["live"])
    }

    func testCancellationAtProgressBoundaryPreservesOriginalAndRecoveryRecord() async throws {
        let folder = try TestFixtures.makeTemporaryDirectory(named: "CancelledReview-" + UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        try Data("still".utf8).write(to: folder.appendingPathComponent("still.jpg"))
        let photos = ReviewAuditPhotos(folder)
        let store = try SQLiteStore.inMemory()
        let executor = ReviewExecutor(store: store, access: FolderAccess(store: store), photos: photos, trash: FixtureTrash())
        let item = Self.item("live")
        let cancelAfterImport: @Sendable (Int, Int) async -> Void = { _, _ in
            withUnsafeCurrentTask { $0?.cancel() }
        }
        let operation = Task.detached {
            await executor.convertLivePhotosToStills([item], progress: cancelAfterImport)
        }
        let events = await operation.value
        let result = try XCTUnwrap(events.first)
        XCTAssertEqual(result.state, .interrupted)
        XCTAssertEqual(result.replacementPhotoID, "replacement-live")
        let deletions = await photos.deletions
        XCTAssertTrue(deletions.isEmpty)
        let stored = try await store.cleanupActivity(id: result.id)
        XCTAssertEqual(stored?.state, .interrupted)
    }

    @MainActor
    func testConfirmedPhotosMustStillExistWithIdenticalResources() throws {
        let model = CleanupModel(store: try SQLiteStore.inMemory())
        let original = Self.item("live")
        var changed = original
        changed.resources.swapAt(0, 1)
        XCTAssertEqual(changed.reviewKey, original.reviewKey)
        model.result = AnalysisResult(
            generation: UUID(), scopeID: model.scope.id, settings: model.settings, items: [changed], groups: [])
        XCTAssertTrue(model.validatesPhotoConfirmation([changed], tool: .formatPairs))
        XCTAssertFalse(model.validatesPhotoConfirmation([original], tool: .formatPairs))
        model.keepResource(original, index: 0)
        XCTAssertFalse(model.isBusy)
        XCTAssertNotNil(model.error)
        model.convertLivePhotosToStills([Self.item("removed")])
        XCTAssertFalse(model.isBusy)
        XCTAssertNil(model.task)
        XCTAssertFalse(model.validatesPhotoConfirmation([changed, changed], tool: .livePhotos))
    }

    @MainActor
    func testUnavailableExplicitLiveSelectionNeverFallsBackToAll() {
        let available = Self.item("yes")
        var unavailable = Self.item("no")
        unavailable.isDownloaded = false
        let items = [available, unavailable]
        XCTAssertEqual(CleanupModel.liveConversionTargets(items: items, selected: []), [available])
        XCTAssertTrue(CleanupModel.liveConversionTargets(items: items, selected: [unavailable]).isEmpty)
        XCTAssertEqual(CleanupModel.liveConversionTargets(items: items, selected: items), [available])
    }

    @MainActor
    func testBatchHeadroomSaturatesBeforeDoubling() {
        var large = Self.item("large")
        large.bytes = .max
        let check = CleanupModel.checkCompressionDiskHeadroom(for: [large, Self.item("other")])
        XCTAssertEqual(check.requiredBytes, .max)
    }
}
