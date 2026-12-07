import XCTest
import SwiftData
import Photos
@testable import Tidybyte

/// Saved swipe decks: decisions survive a quit, a keep beats a delete mark in
/// another deck, and Reduce Swipe Motion only changes the drawing.
@MainActor
final class SavedSwipeSessionTests: XCTestCase {
    private var container: ModelContainer!

    override func setUp() async throws {
        try await super.setUp()
        let schema = Schema([SwipeRecord.self, SwipeDeckEntry.self])
        container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }

    override func tearDown() async throws {
        container = nil
        try await super.tearDown()
    }

    private var context: ModelContext { container.mainContext }

    private func decisions(_ deckKey: String) -> [String: SwipeDeckDecision] {
        SwipeDeckStore.decisions(deckKey: deckKey, context: context).reduce(into: [:]) {
            $0[$1.assetLocalIdentifier] = $1.deckDecision
        }
    }

    // MARK: - Store

    func testLiveReviewPrunesSavedDecisionsOnlyFromACompleteLibrary() {
        let key = SwipeDeckStore.livePhotosKey
        let entries: [(String, SwipeDeckDecision)] = [("c", .convert), ("k", .keepLive), ("m", .marked)]
        for status in [PHAuthorizationStatus.authorized, .limited, .denied, .restricted, .notDetermined] {
            for loaded in [false, true] {
                for mask in 0..<8 {
                    let listed = Set(entries.indices.filter { mask & (1 << $0) != 0 }.map { entries[$0].0 })
                    for (id, choice) in entries { SwipeDeckStore.record(choice, assetId: id, deckKey: key, context: context) }
                    let visible = LivePhotosConverterView.savedReviewDecisions(listed: listed, loaded: loaded,
                                                                               authorization: status, context: context)
                    XCTAssertEqual(visible, ["c": true, "k": false].filter { listed.contains($0.key) })
                    let fresh = ModelContext(container)
                    let kept = SwipeDeckStore.decisions(deckKey: key, context: fresh)
                    let expected = entries.filter { !loaded || status != .authorized || listed.contains($0.0) }
                    XCTAssertEqual(Dictionary(uniqueKeysWithValues: kept.map { ($0.assetLocalIdentifier, $0.decision) }),
                                   Dictionary(uniqueKeysWithValues: expected.map { ($0.0, $0.1.rawValue) }))
                }
            }
        }
    }

    func testUndoFetchMaterializesOnlyTheRequestedRowsInTheSelectedDeck() throws {
        let ids = ["one", "two", "three"]
        for mask in 0..<8 {
            let remove = Set(ids.enumerated().compactMap { mask & (1 << $0.offset) == 0 ? nil : $0.element })
            for deck in ["left", "right"] {
                let prefix = "\(mask)-\(deck)-"
                let target = prefix + deck, other = prefix + "other"
                for name in [target, other] {
                    for id in ids { SwipeDeckStore.record(.marked, assetId: id, deckKey: name, context: context) }
                }
                var fetches = 0
                let ok = SwipeDeckStore.remove(assetIds: remove, deckKey: target, context: context) { context, descriptor in
                    fetches += 1
                    let fetched = try context.fetch(descriptor)
                    XCTAssertEqual(Set(fetched.map(\.deckKey)), [target])
                    XCTAssertEqual(Set(fetched.map(\.assetLocalIdentifier)), remove)
                    XCTAssertEqual(fetched.count, remove.count)
                    return fetched
                }
                XCTAssertTrue(ok)
                XCTAssertEqual(fetches, remove.isEmpty ? 0 : 1)
                XCTAssertEqual(Set(decisions(target).keys), Set(ids).subtracting(remove))
                XCTAssertEqual(Set(decisions(other).keys), Set(ids))
            }
        }
    }

    func testSavedDeckWriteErrorsReachTheSessionForMarksAndUnmarks() throws {
        let folder = URL.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let url = folder.appending(path: "swipes.store")
        let schema = Schema([SwipeRecord.self, SwipeDeckEntry.self])
        let ids = ["a", "b", "c"]
        let writable = ModelConfiguration(schema: schema, url: url, cloudKitDatabase: .none)
        do {
            let seed = try ModelContainer(for: schema, configurations: [writable])
            for id in ids { XCTAssertTrue(SwipeDeckStore.record(.marked, assetId: id, deckKey: "test", context: seed.mainContext)) }
        }
        for canSave in [false, true] {
            let configuration = ModelConfiguration(schema: schema, url: url, allowsSave: canSave, cloudKitDatabase: .none)
            let disk = try ModelContainer(for: schema, configurations: [configuration])
            for id in ids {
                let context = ModelContext(disk)
                context.autosaveEnabled = false
                let session = SwipeSessionViewModel(filter: .allMedia, deckKey: "test", photoService: .shared, modelContext: context)
                session.assets = [makeAsset(id: id)]
                session.swipeLeft()
                XCTAssertEqual(session.errorMessage, canSave ? nil : L10n.string("Couldn't save your changes. Please try again."))
                context.rollback()
                session.errorMessage = nil
                session.applyDeletionReview(keeping: [id])
                XCTAssertEqual(session.errorMessage, canSave ? nil : L10n.string("Couldn't save your changes. Please try again."))
                context.rollback()
            }
        }
    }

    func testRecordReplacesTheEarlierDecisionInTheSameDeck() {
        SwipeDeckStore.record(.skip, assetId: "a", deckKey: "allMedia", context: context)
        SwipeDeckStore.record(.keep, assetId: "a", deckKey: "allMedia", context: context)
        XCTAssertEqual(decisions("allMedia"), ["a": .keep])
    }

    /// A photo kept anywhere must never be deleted from a deck left for later.
    func testAKeepClearsDeleteMarksInOtherDecks() {
        SwipeDeckStore.record(.marked, assetId: "a", deckKey: "blurry", context: context)
        SwipeDeckStore.record(.marked, assetId: "a", deckKey: "allMedia", context: context)
        XCTAssertEqual(SwipeDeckStore.markedByDeck(context: context), ["blurry": ["a"], "allMedia": ["a"]])

        SwipeDeckStore.record(.keep, assetId: "a", deckKey: "notSwipedYet", context: context)

        XCTAssertEqual(SwipeDeckStore.markedByDeck(context: context), [:])
        XCTAssertEqual(decisions("notSwipedYet"), ["a": .keep])
    }

    func testAMarkLeavesOtherDecksAlone() {
        SwipeDeckStore.record(.keep, assetId: "a", deckKey: "allMedia", context: context)
        SwipeDeckStore.record(.marked, assetId: "a", deckKey: "blurry", context: context)
        XCTAssertEqual(decisions("allMedia"), ["a": .keep])
        XCTAssertEqual(decisions("blurry"), ["a": .marked])
    }

    /// A photo that left the library leaves every deck.
    func testRemoveEverywhere() {
        SwipeDeckStore.record(.marked, assetId: "a", deckKey: "d1", context: context)
        SwipeDeckStore.record(.keep, assetId: "a", deckKey: "d2", context: context)
        SwipeDeckStore.record(.keep, assetId: "b", deckKey: "d2", context: context)
        SwipeDeckStore.removeEverywhere(assetIds: ["a"], context: context)
        XCTAssertEqual(decisions("d1"), [:])
        XCTAssertEqual(decisions("d2"), ["b": .keep])
    }

    func testLibraryVisibilityAndPermissionChangesControlCrossDeckPruning() async {
        let originalAccess = SavedScanStore.canTrustLibrary
        defer { SavedScanStore.canTrustLibrary = originalAccess }
        let ids = ["a", "b", "c"]
        for before in [false, true] {
            for after in [false, true] {
                for mask in 0..<8 {
                    var full = before
                    SavedScanStore.canTrustLibrary = { full }
                    let live = Set(ids.indices.filter { mask & (1 << $0) != 0 }.map { ids[$0] })
                    SwipeDeckStore.removeEverywhere(assetIds: Set(ids + ["untargeted"]), context: context)
                    for id in ids {
                        SwipeDeckStore.record(.album, assetId: id, deckKey: "archive", context: context)
                        SwipeDeckStore.record(.marked, assetId: id, deckKey: "home", context: context)
                    }
                    SwipeDeckStore.record(.marked, assetId: "b", deckKey: "second", context: context)
                    SwipeDeckStore.record(.keep, assetId: "untargeted", deckKey: "archive", context: context)
                    let counts = await SwipeHomeView.liveMarkedCounts(context: context) { requested in
                        XCTAssertEqual(Set(requested), Set(ids))
                        full = after
                        return live
                    }
                    XCTAssertEqual(counts["home"] ?? 0, live.count)
                    XCTAssertEqual(counts["second"] ?? 0, live.contains("b") ? 1 : 0)
                    let surviving = before && after ? live : Set(ids)
                    let expected = Dictionary(uniqueKeysWithValues: surviving.map { ($0, SwipeDeckDecision.marked) })
                    XCTAssertEqual(decisions("home"), expected)
                    XCTAssertEqual(decisions("second"), expected.filter { $0.key == "b" })
                    let archived = surviving.reduce(into: ["untargeted": SwipeDeckDecision.keep]) { $0[$1] = .album }
                    XCTAssertEqual(decisions("archive"), archived)
                }
            }
        }
    }

    func testLivePhotoResumeKeepsSavedDecisionsBelowTheUndoFloor() {
        let ids = ["a", "b", "c"]
        for state in 0..<27 {
            let saved = ids.indices.reduce(into: ["gone": true]) { result, index in
                let digit = state / [1, 3, 9][index] % 3
                if digit != 0 { result[ids[index]] = digit == 2 }
            }
            let restored = saved.filter { ids.contains($0.key) }
            for start in ids + ["gone"] {
                var deck = LivePhotoReviewDeck(ids: ids, startingAt: start, saved: saved)
                let offset = ids.firstIndex(of: start) ?? 0
                let rotated = ids.indices.map { ids[($0 + offset) % ids.count] }
                let pending = rotated.filter { restored[$0] == nil }
                XCTAssertEqual(deck.ids, ids.filter { restored[$0] != nil } + pending)
                XCTAssertEqual(deck.decisions, restored)
                for id in pending {
                    XCTAssertEqual(deck.current, id)
                    deck.decide(convert: true, shownIds: Set(ids))
                }
                XCTAssertTrue(deck.isFinished)
                for _ in pending { deck.undo() }
                XCTAssertFalse(deck.canUndo)
                let reopened = deck
                deck.undo()
                XCTAssertEqual(deck, reopened)
                XCTAssertEqual(deck.decisions, restored)
            }
        }
    }

    func testRemoveByKindKeepsTheOtherKinds() {
        SwipeDeckStore.record(.keep, assetId: "a", deckKey: "d", context: context)
        SwipeDeckStore.record(.marked, assetId: "b", deckKey: "d", context: context)
        SwipeDeckStore.remove([.keep, .skip, .album], deckKey: "d", context: context)
        XCTAssertEqual(decisions("d"), ["b": .marked])
    }

    // MARK: - Deck keys

    func testDeckKeys() {
        XCTAssertEqual(SwipeFilter.allMedia.deckKey, "allMedia")
        XCTAssertEqual(SwipeFilter.specificAlbum(id: "x").deckKey, "album.x")
        XCTAssertNil(SwipeFilter.customAssetIds(["a"]).deckKey, "a tool or Storage row names its own deck")
        let morning = Calendar.current.date(from: DateComponents(year: 2024, month: 3, day: 5, hour: 8))!
        let evening = Calendar.current.date(from: DateComponents(year: 2024, month: 3, day: 5, hour: 21))!
        XCTAssertEqual(SwipeFilter.allMediaBefore(date: morning).deckKey, "allMediaBefore.2024-03-05")
        XCTAssertEqual(SwipeFilter.allMediaBefore(date: morning).deckKey, SwipeFilter.allMediaBefore(date: evening).deckKey)
        XCTAssertEqual(SwipeSessionRoute(filter: .customAssetIds(["a"]), deckKey: "blurry").deckKey, "blurry")
        XCTAssertEqual(SwipeSessionRoute(filter: .screenshots).deckKey, "screenshots")
    }

    /// Feed the first visible card through the normal swipe action. Supplying
    /// its summary keeps this routing/persistence test independent of PhotoKit.
    private func markFirst(_ route: SwipeSessionRoute, expected: String) throws {
        guard case .customAssetIds(let ids) = route.filter else { return XCTFail("Expected a tool's asset list") }
        let id = try XCTUnwrap(ids.first)
        XCTAssertEqual(id, expected)
        let session = SwipeSessionViewModel(filter: route.filter, deckKey: route.deckKey,
                                           photoService: PhotoLibraryService(), modelContext: context)
        session.assets = [makeAsset(id: id)]
        session.swipeLeft()
        XCTAssertEqual(session.pendingDeletionIds, [id])
    }

    private func restoredMarks(_ route: SwipeSessionRoute) throws -> Set<String> {
        let key = try XCTUnwrap(route.deckKey)
        return SwipeDeckStore.markedIds(deckKey: key, context: ModelContext(container))
    }

    func testSearchingFromEveryCategoryLeavesOnlyCategoryReviewsSaved() async throws {
        let vm = SmartCategoriesViewModel(search: { _, _ in
            PhotoSearchResult(query: .init(requiredGroups: [["ticket"]], excludedLabels: []), message: nil)
        })
        for (index, category) in PhotoCategory.allCases.enumerated() {
            let other = PhotoCategory.allCases[(index + 1) % PhotoCategory.allCases.count]
            let own = makeAsset(id: "own-\(category.rawValue)")
            let hit = makeAsset(id: "hit-\(other.rawValue)")
            vm.categorizedPhotos = [
                CategorizedPhoto(id: own.id, asset: own, categories: [category]),
                CategorizedPhoto(id: hit.id, asset: hit, categories: [other], contentLabels: ["ticket": 1], wasAnalyzed: true)
            ]
            vm.activeCategory = category
            vm.searchText = " \n"
            let categoryRoute = vm.swipeReviewRoute
            XCTAssertEqual(categoryRoute.deckKey, "smartCategory.\(category.rawValue)")
            try markFirst(categoryRoute, expected: own.id)

            vm.searchText = " ticket "
            await vm.submitSearch()?.value
            let searchRoute = vm.swipeReviewRoute
            XCTAssertNil(searchRoute.deckKey)
            try markFirst(searchRoute, expected: hit.id)
            vm.searchText = ""
            XCTAssertEqual(try restoredMarks(vm.swipeReviewRoute), [own.id])
            let allMarks = SwipeDeckStore.markedByDeck(context: ModelContext(container))
            XCTAssertFalse(allMarks.values.contains { $0.contains(hit.id) })
        }
    }

    func testEveryTextPhotoAgeRestoresOnlyItsOwnMarksAfterChangingSort() throws {
        let vm = TextPhotosViewModel()
        let cases: [(TextPhotoAge, Int)] = [(.twoWeeks, 20), (.oneMonth, 45), (.threeMonths, 150), (.oneYear, 500)]
        XCTAssertEqual(Set(cases.map(\.0)), Set(TextPhotoAge.allCases))
        vm.photos = cases.map { _, days in
            let id = "\(days)d"
            let asset = makeAsset(id: id, taken: Date().addingTimeInterval(-Double(days) * 86_400))
            return TextPhoto(id: id, asset: asset, characterCount: 100)
        }
        vm.sortOrder = .newest
        for (age, days) in cases {
            vm.age = age
            let route = vm.swipeReviewRoute
            XCTAssertEqual(route.deckKey, "textPhotos.\(age.rawValue)")
            XCTAssertEqual(try restoredMarks(route), [])
            try markFirst(route, expected: "\(days)d")
        }
        for order in TextPhotosViewModel.sortOptions {
            vm.sortOrder = order
            for (age, days) in cases {
                vm.age = age
                XCTAssertEqual(try restoredMarks(vm.swipeReviewRoute), ["\(days)d"])
            }
        }
    }

    private func storageRoute(_ action: StorageAction) throws -> SwipeSessionRoute {
        let navigation = AppNavigation()
        action.open(in: navigation)
        let key = navigation.pendingSwipeDeckKey
        return SwipeSessionRoute(filter: try XCTUnwrap(navigation.consumePendingSwipeFilter()), deckKey: key)
    }

    func testSavedFromAppsResumesAcrossBothStorageEntryPoints() throws {
        for count in 1...3 {
            for fromReclaim in [true, false] {
                var assets = (0..<count).map { index in
                    var asset = makeAsset(id: "\(count)-\(fromReclaim)-\(index)")
                    asset.assetOrigin = .savedFromApp
                    return asset
                }
                let localIds = assets.map(\.id)
                let first = try XCTUnwrap(localIds.first)
                if count > 1 {
                    // The source breakdown also includes items stored only in iCloud.
                    var cloudAsset = makeAsset(id: "cloud", taken: .now, locallyAvailable: false)
                    cloudAsset.assetOrigin = .savedFromApp
                    assets.append(cloudAsset)
                }
                let sourceIds = assets.map(\.id)
                assets.insert(makeAsset(id: "unrelated"), at: 0)
                let groups = StorageDashboardViewModel.breakdowns(from: assets)
                let source = try XCTUnwrap(groups.bySource.first { $0.id == AssetOrigin.savedFromApp.rawValue })
                let wins = StorageDashboardViewModel.makeWins(buckets: ReclaimBucketer.buckets(from: assets, largeFileThresholdBytes: .max))
                let win = try XCTUnwrap(wins.first { $0.id == "savedFromApps" })
                let reclaim = try storageRoute(win.action)
                let breakdown = try storageRoute(source.swipeAction)
                XCTAssertEqual(reclaim.filter, .customAssetIds(localIds))
                XCTAssertEqual(breakdown.filter, .customAssetIds(sourceIds))
                XCTAssertEqual(reclaim.deckKey, "storage.savedFromApp")
                XCTAssertEqual(breakdown.deckKey, reclaim.deckKey)
                let (writer, reader) = fromReclaim ? (reclaim, breakdown) : (breakdown, reclaim)
                XCTAssertFalse(try restoredMarks(reader).contains(first))
                try markFirst(writer, expected: first)
                XCTAssertTrue(try restoredMarks(reader).contains(first))
            }
        }
    }

    func testUnknownYearMarksSurviveLanguageChangesWithoutEnteringTheUnknownSourceDeck() throws {
        let original = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(original) }
        let undated = makeAsset(id: "undated", taken: nil)
        var labels = Set<String>()
        for language in [AppLanguage.english, .german, .french] {
            LanguagePreferenceStore.save(language)
            let groups = StorageDashboardViewModel.breakdowns(from: [undated])
            let year = try XCTUnwrap(groups.byYear.first)
            let source = try XCTUnwrap(groups.bySource.first)
            labels.insert(year.label)
            let route = try storageRoute(year.swipeAction)
            XCTAssertEqual(route.deckKey, "storage.year.0")
            if language == .english { try markFirst(route, expected: undated.id) }
            XCTAssertEqual(try restoredMarks(route), [undated.id])
            XCTAssertEqual(try restoredMarks(storageRoute(source.swipeAction)), [])
        }
        XCTAssertGreaterThan(labels.count, 1, "The displayed year label must actually change in this fixture")
    }

    // MARK: - Session

    private func makeSession(deckKey: String? = "allMedia", assetCount: Int = 3) -> SwipeSessionViewModel {
        let viewModel = SwipeSessionViewModel(
            filter: .allMedia,
            deckKey: deckKey,
            photoService: PhotoLibraryService(),
            modelContext: context
        )
        viewModel.assets = (0..<assetCount).map { makeAsset(id: "asset-\($0)") }
        viewModel.loadDetails = { _ in [:] }
        return viewModel
    }

    func testEveryDecisionIsSavedAndUndoRemovesIt() async {
        let session = makeSession()
        session.swipeLeft()
        session.swipeRight()
        session.skip()
        XCTAssertEqual(decisions("allMedia"), ["asset-0": .marked, "asset-1": .keep, "asset-2": .skip])

        await session.undo()
        XCTAssertEqual(decisions("allMedia"), ["asset-0": .marked, "asset-1": .keep])
    }

    /// Reopening a saved deck brings its delete marks back as pending, with
    /// the tally rebuilt from the saved decisions.
    func testReopeningASavedDeckRestoresItsMarks() async {
        SwipeDeckStore.record(.marked, assetId: "asset-0", deckKey: "allMedia", context: context)
        SwipeDeckStore.record(.keep, assetId: "asset-1", deckKey: "allMedia", context: context)
        let reopened = SwipeSessionViewModel(filter: .allMedia, deckKey: "allMedia", photoService: PhotoLibraryService(), modelContext: context)
        let marked = makeAsset(id: "asset-0")
        reopened.loadDetails = { ids in ids.contains("asset-0") ? ["asset-0": marked] : [:] }

        await reopened.loadAssetsIfNeeded()

        XCTAssertEqual(reopened.pendingDeletionIds, ["asset-0"])
        XCTAssertEqual(reopened.pendingDeletionBytes, 8_000_000)
        XCTAssertEqual(reopened.sessionStats.keptCount, 1)
        XCTAssertTrue(reopened.needsDeletionDecision)
    }

    /// A keep in another deck clears the mark in the store; the deck that still
    /// holds it in memory must not delete it.
    func testCommitSkipsAPhotoKeptInAnotherDeck() async {
        let session = makeSession()
        session.swipeLeft()
        SwipeDeckStore.record(.keep, assetId: "asset-0", deckKey: "blurry", context: context)

        await session.commitDeletions()

        XCTAssertTrue(session.pendingDeletionIds.isEmpty)
        XCTAssertFalse(session.deletionCommitted, "nothing was sent to Photos")
    }

    func testStaleMarkActionsPreserveNewerDecisionsInsideAndAcrossDecks() async {
        enum Action: CaseIterable { case review, discard, undo, commit }
        for action in Action.allCases {
            for sameDeck in [false, true] {
                for replacement in [SwipeDeckDecision.keep, .skip, .album] {
                    let original = "\(action)-\(sameDeck)-\(replacement.rawValue)"
                    let destination = sameDeck ? original : original + "-other"
                    let session = makeSession(deckKey: original)
                    session.swipeLeft()
                    XCTAssertTrue(SwipeDeckStore.record(.keep, assetId: "asset-1", deckKey: original, context: context))
                    XCTAssertTrue(SwipeDeckStore.record(replacement, assetId: "asset-0", deckKey: destination, context: context))
                    switch action {
                    case .review:
                        session.applyDeletionReview(keeping: ["asset-0", "asset-1", "unknown"])
                    case .discard:
                        session.discardPendingDeletions()
                    case .undo:
                        await session.undo()
                    case .commit:
                        await session.commitDeletions()
                        XCTAssertFalse(session.deletionCommitted)
                    }
                    XCTAssertTrue(session.pendingDeletionIds.isEmpty)
                    XCTAssertEqual(decisions(destination)["asset-0"], replacement)
                    XCTAssertEqual(decisions(original)["asset-1"], .keep)
                }
            }
        }
    }

    func testKeepAllItemsUnmarksTheSavedMarks() {
        let session = makeSession()
        session.swipeLeft()
        session.discardPendingDeletions()
        XCTAssertEqual(decisions("allMedia"), [:])
    }

    func testAnUnsavedDeckWritesNothing() {
        let session = makeSession(deckKey: nil)
        session.swipeLeft()
        session.swipeRight()
        XCTAssertTrue(SwipeDeckStore.decisions(deckKey: "allMedia", context: context).isEmpty)
    }

    /// "Keep for Later" ends the need to decide, but only for a saved deck.
    func testKeepForLaterReleasesASavedDeckOnly() {
        let saved = makeSession()
        saved.swipeLeft()
        XCTAssertTrue(saved.needsDeletionDecision)
        saved.keepMarksForLater()
        XCTAssertFalse(saved.needsDeletionDecision)
        XCTAssertTrue(saved.hasPendingDeletions, "the marks stay")
        saved.swipeLeft()
        XCTAssertTrue(saved.needsDeletionDecision, "a new mark asks again")

        let unsaved = makeSession(deckKey: nil)
        unsaved.swipeLeft()
        unsaved.keepMarksForLater()
        XCTAssertTrue(unsaved.needsDeletionDecision, "an unsaved deck would lose its marks")
    }

    func testAFinishedSavedDeckCanStartOver() {
        let session = makeSession(assetCount: 1)
        XCTAssertFalse(session.canStartOver)
        session.swipeRight()
        XCTAssertTrue(session.canStartOver)
        XCTAssertFalse(makeSession(deckKey: nil, assetCount: 0).canStartOver)
    }

    func testUndecidedDeckDropsDecidedPhotos() {
        let deck = ["a", "b", "c"].map(makeAsset)
        XCTAssertEqual(SwipeSessionViewModel.undecidedDeck(deck, decided: ["b"]).map(\.id), ["a", "c"])
        XCTAssertEqual(SwipeSessionViewModel.undecidedDeck(deck, decided: []).map(\.id), ["a", "b", "c"])
    }

    // MARK: - Live Photo review

    func testLivePhotoReviewResumesAfterSavedDecisions() {
        let deck = LivePhotoReviewDeck(ids: ["a", "b", "c", "d"], startingAt: "c", saved: ["b": true, "gone": true])
        XCTAssertEqual(deck.ids, ["b", "c", "d", "a"], "decided photos first, then the tapped one")
        XCTAssertEqual(deck.current, "c")
        XCTAssertEqual(deck.markedIds, ["b"])
        XCTAssertEqual(deck.decisions, ["b": true], "a photo no longer listed is dropped")
        XCTAssertFalse(deck.canUndo, "undo does not reach past a quit")
    }

    func testLivePhotoReviewWithEverythingDecidedIsFinished() {
        let deck = LivePhotoReviewDeck(ids: ["a", "b"], saved: ["a": false, "b": true])
        XCTAssertTrue(deck.isFinished)
        XCTAssertEqual(deck.markedIds, ["b"])
    }

    // MARK: - Reduce Swipe Motion

    func testReducedMotionDrawsAQuarterOfTheDragWithNoTilt() {
        let drag = CGSize(width: 200, height: -40)
        let full = SwipeMotionStyle.drawn(drag, reduced: false)
        XCTAssertEqual(full.offset, drag)
        XCTAssertEqual(full.degrees, 10)
        let reduced = SwipeMotionStyle.drawn(drag, reduced: true)
        XCTAssertEqual(reduced.offset, CGSize(width: 50, height: -10))
        XCTAssertEqual(reduced.degrees, 0)
    }

    private func makeAsset(id: String) -> AssetSummary {
        makeAsset(id: id, taken: .now)
    }

    private func makeAsset(id: String, taken: Date?, locallyAvailable: Bool = true) -> AssetSummary {
        AssetSummary(
            id: id,
            mediaType: .photo,
            creationDate: taken,
            modificationDate: .now,
            pixelWidth: 4032,
            pixelHeight: 3024,
            duration: 0,
            fileSize: 8_000_000,
            filename: "\(id).jpg",
            isFavorite: false,
            isBurst: false,
            burstIdentifier: nil,
            isLivePhoto: false,
            isScreenshot: false,
            isLocallyAvailable: locallyAvailable
        )
    }
}
