import XCTest
import SwiftData
@testable import Tidybyte

/// Reloading a deck while its rows or its undo stack change underneath.
@MainActor
final class SwipeDeckReloadTests: XCTestCase {
    private var schema: Schema { Schema([SwipeRecord.self, SwipeDeckEntry.self]) }

    private func makeAsset(_ id: String) -> AssetSummary {
        AssetSummary(
            id: id, mediaType: .photo, creationDate: .now, modificationDate: nil,
            pixelWidth: 640, pixelHeight: 480, duration: 0, fileSize: 100, filename: nil,
            isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
            isScreenshot: false, isLocallyAvailable: true
        )
    }

    private func makeSession(context: ModelContext) -> SwipeSessionViewModel {
        // An empty id list: a reload gives an empty deck on any test library.
        let session = SwipeSessionViewModel(
            filter: .customAssetIds([]), deckKey: "deck", photoService: PhotoLibraryService(), modelContext: context
        )
        session.loadDetails = { _ in [:] }
        session.addAssetToAlbum = { _, _ in }
        session.removeAssetFromAlbum = { _, _ in }
        return session
    }

    /// Restoring prunes the missing photo's row on the same context, so the
    /// restore must not read the rows afterwards.
    func testRestoreSurvivesAMarkedPhotoMissingFromTheLibrary() async throws {
        let originalTrust = SavedScanStore.canTrustLibrary
        SavedScanStore.canTrustLibrary = { true }
        defer { SavedScanStore.canTrustLibrary = originalTrust }
        let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let configuration = ModelConfiguration(
            schema: schema, url: folder.appending(path: "swipes.store"), cloudKitDatabase: .none
        )
        do {
            let seed = try ModelContainer(for: schema, configurations: [configuration])
            for id in ["missing", "present"] {
                XCTAssertTrue(SwipeDeckStore.record(.marked, assetId: id, deckKey: "deck", context: seed.mainContext))
            }
            XCTAssertTrue(SwipeDeckStore.record(.keep, assetId: "kept", deckKey: "deck", context: seed.mainContext))
        }

        let disk = try ModelContainer(for: schema, configurations: [configuration])
        let session = makeSession(context: disk.mainContext)
        let present = makeAsset("present")
        session.loadDetails = { ids in ids.contains("present") ? ["present": present] : [:] }

        await session.loadAssetsIfNeeded()

        XCTAssertTrue(session.hasLoadedInitialAssets)
        XCTAssertEqual(session.pendingDeletionIds, ["present"])
        XCTAssertEqual(session.sessionStats.deletedCount, 1)
        XCTAssertEqual(session.sessionStats.keptCount, 1)
        XCTAssertEqual(Set(SwipeDeckStore.savedDecisions(deckKey: "deck", context: disk.mainContext).map(\.assetId)),
                       ["present", "kept"])
    }

    /// A row from a newer version, or a damaged one, must not hide its photo.
    func testAnUnreadableDecisionIsLeftOut() throws {
        let container = try ModelContainer(
            for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)]
        )
        let context = container.mainContext
        let unknown = SwipeDeckEntry(deckKey: "deck", assetLocalIdentifier: "b", decision: .keep)
        unknown.decision = "from-the-future"
        context.insert(unknown)
        context.insert(SwipeDeckEntry(deckKey: "deck", assetLocalIdentifier: "a", decision: .keep))
        try context.save()
        XCTAssertEqual(SwipeDeckStore.savedDecisions(deckKey: "deck", context: context),
                       [SavedSwipeDecision(assetId: "a", decision: .keep)])
    }

    private func fileFirstCard(of session: SwipeSessionViewModel) async {
        session.assets = [makeAsset("a"), makeAsset("b")]
        session.keepWithAlbum()
        let failure = await session.addToAlbum(albumId: "album")
        XCTAssertNil(failure)
        XCTAssertEqual(session.undoStack.count, 1)
    }

    func testUndoDuringAReloadCleansUpWithoutTouchingTheNewDeck() async throws {
        let container = try ModelContainer(
            for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)]
        )
        let context = container.mainContext
        let session = makeSession(context: context)
        await fileFirstCard(of: session)
        XCTAssertEqual(try context.fetch(FetchDescriptor<SwipeRecord>()).count, 1)
        session.removeAssetFromAlbum = { [weak session] _, _ in
            session?.retryLoad()
            await session?.loadAssetsIfNeeded()
        }

        await session.undo { XCTFail("The card did not come back") }

        XCTAssertTrue(session.assets.isEmpty)
        XCTAssertEqual(session.currentIndex, 0)
        XCTAssertTrue(session.undoStack.isEmpty)
        XCTAssertFalse(session.isPerformingMutation)
        // The photo did leave the album, so its records go.
        XCTAssertEqual(session.sessionStats.organizedCount, 0)
        XCTAssertTrue(try context.fetch(FetchDescriptor<SwipeRecord>()).isEmpty)
        XCTAssertTrue(SwipeDeckStore.savedDecisions(deckKey: "deck", context: context).isEmpty)
    }

    func testStartOverAndACancelledLoadLeaveAnUndoInFlightAlone() async throws {
        let container = try ModelContainer(
            for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)]
        )
        let session = makeSession(context: container.mainContext)
        await fileFirstCard(of: session)
        session.removeAssetFromAlbum = { [weak session] _, _ in
            await session?.startOver()
            session?.cancelLoading()
        }
        var undone = 0

        await session.undo { undone += 1 }

        XCTAssertEqual(undone, 1)
        XCTAssertEqual(session.assets.map(\.id), ["a", "b"])
        XCTAssertEqual(session.currentAsset?.id, "a")
        XCTAssertTrue(session.undoStack.isEmpty)
    }
}
