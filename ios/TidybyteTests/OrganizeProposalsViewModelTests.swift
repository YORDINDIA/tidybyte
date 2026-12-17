import XCTest
@testable import Tidybyte

private struct BoomError: LocalizedError {
    var errorDescription: String? { "Boom" }
}

@MainActor
final class OrganizeProposalsViewModelTests: XCTestCase {
    private func makeModel(_ service: FakeOrganizeService,
                           candidates: [OrganizeCandidate]) -> OrganizeProposalsViewModel {
        OrganizeProposalsViewModel(candidates: candidates, service: service, fetchSummaries: { _ in [:] })
    }

    /// Yields until the model reaches `phase`, or fails after a bounded wait.
    private func waitFor(_ model: OrganizeProposalsViewModel,
                         _ phase: OrganizeProposalsViewModel.Phase,
                         file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<5_000 where model.phase != phase {
            await Task.yield()
        }
        XCTAssertEqual(model.phase, phase, file: file, line: line)
    }

    /// Three candidates: two new albums and one already complete in an album.
    private func sampleSet() -> (FakeOrganizeService, [OrganizeCandidate]) {
        let trip = OrganizeFixtures.candidate(key: "trip.a", kind: .trip, title: "Lisbon",
                                              ids: OrganizeFixtures.ids("a", 3))
        let food = OrganizeFixtures.candidate(key: "smartCategory.food", kind: .category, title: "Food",
                                              ids: OrganizeFixtures.ids("f", 2))
        let pets = OrganizeFixtures.candidate(key: "smartCategory.pets", kind: .category, title: "Pets",
                                              ids: OrganizeFixtures.ids("p", 2))
        let done = OrganizeFixtures.candidate(key: "smartCategory.nature", kind: .category, title: "Nature",
                                              ids: OrganizeFixtures.ids("n", 2))
        let proposals = [
            OrganizeFixtures.proposal(trip, isSelected: false),
            OrganizeFixtures.proposal(food, isSelected: false),
            OrganizeFixtures.proposal(pets, isSelected: false),
            OrganizeFixtures.proposal(done, target: .existing(albumId: "album-1", title: "Nature"),
                                      existingMembers: Set(OrganizeFixtures.ids("n", 2)))
        ]
        let fake = FakeOrganizeService(
            proposals: proposals,
            targets: [AlbumTargetInfo(id: "album-1", title: "Nature", count: 2),
                      AlbumTargetInfo(id: "album-2", title: "Lisbon 2023", count: 9)],
            albumMembers: ["album-1": Set(OrganizeFixtures.ids("n", 2))])
        return (fake, [trip, food, pets, done])
    }

    // MARK: Loading and selection

    func testLoadSelectsHighConfidenceRowsOnly() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        XCTAssertEqual(model.phase, .review)
        let selected = Set(model.selected.map(\.id))
        XCTAssertEqual(selected, ["trip.a", "smartCategory.food", "smartCategory.pets"])
    }

    func testLessCertainAndCompleteRowsStartUnselectedWhateverTheServiceSays() async {
        let less = OrganizeFixtures.candidate(key: "shop", kind: .screenshots, title: "Shopping",
                                              ids: OrganizeFixtures.ids("s", 2), lessCertain: true)
        let complete = OrganizeFixtures.candidate(key: "done", title: "Done", ids: OrganizeFixtures.ids("d", 2))
        let seededLess = OrganizeFixtures.proposal(less, isSelected: true)
        let seededComplete = OrganizeFixtures.proposal(complete, target: .existing(albumId: "x", title: "X"),
                                                       existingMembers: Set(OrganizeFixtures.ids("d", 2)),
                                                       isSelected: true)
        let fake = FakeOrganizeService(proposals: [seededLess, seededComplete])
        let model = makeModel(fake, candidates: [less, complete])
        await model.load()
        XCTAssertFalse(model.proposals.first { $0.id == "shop" }?.isSelected ?? true)
        XCTAssertFalse(model.proposals.first { $0.id == "done" }?.isSelected ?? true)

        model.toggleSelection("done")
        XCTAssertFalse(model.proposals.first { $0.id == "done" }?.isSelected ?? true, "A complete row cannot be selected")
        model.toggleSelection("shop")
        XCTAssertTrue(model.proposals.first { $0.id == "shop" }?.isSelected ?? false)
    }

    func testLoadFailureShowsErrorStateThenRetryRecovers() async {
        let (fake, candidates) = sampleSet()
        await fake.failProposals(with: BoomError())
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        XCTAssertEqual(model.phase, .failed("Boom"))

        await fake.failProposals(with: nil)
        await model.load()
        XCTAssertEqual(model.phase, .review)
        XCTAssertFalse(model.proposals.isEmpty)
    }

    func testRowsAreSortedOnceByKindThenPhotoCount() async {
        let small = OrganizeFixtures.candidate(key: "small", kind: .trip, title: "Small", ids: OrganizeFixtures.ids("s", 2))
        let big = OrganizeFixtures.candidate(key: "big", kind: .trip, title: "Big", ids: OrganizeFixtures.ids("b", 9))
        let cat = OrganizeFixtures.candidate(key: "cat", kind: .category, title: "Cat", ids: OrganizeFixtures.ids("c", 50))
        let fake = FakeOrganizeService(proposals: [
            OrganizeFixtures.proposal(cat), OrganizeFixtures.proposal(small), OrganizeFixtures.proposal(big)
        ])
        let model = makeModel(fake, candidates: [small, big, cat])
        await model.load()
        XCTAssertEqual(model.proposals.map(\.id), ["big", "small", "cat"])
        XCTAssertEqual(model.sections.map(\.kind), [.trip, .category])
    }

    func testSectionShowsEightRowsThenExpands() async {
        let candidates = (1...10).map {
            OrganizeFixtures.candidate(key: "t\($0)", kind: .trip, title: "T\($0)", ids: OrganizeFixtures.ids("t\($0)", $0))
        }
        let fake = FakeOrganizeService(proposals: candidates.map { OrganizeFixtures.proposal($0) })
        let model = makeModel(fake, candidates: candidates)
        await model.load()

        let trips = model.sections.first { $0.kind == .trip }
        XCTAssertEqual(trips?.total, 10)
        XCTAssertEqual(trips?.rows.count, OrganizeProposalsViewModel.rowLimit)
        XCTAssertEqual(trips?.hiddenCount, 2)

        model.expand(.trip)
        XCTAssertEqual(model.sections.first { $0.kind == .trip }?.rows.count, 10)
    }

    // MARK: Edits

    func testTitleEditFlowsIntoTheWritePlan() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        model.setTitle("trip.a", to: "Lisbon, June 2024")
        model.setTitle("smartCategory.pets", to: "   ")

        await model.write()

        let plan = await fake.writtenPlans.first
        XCTAssertEqual(plan?.items.first { $0.groupKey == "trip.a" }?.title, "Lisbon, June 2024")
        XCTAssertEqual(plan?.items.first { $0.groupKey == "smartCategory.pets" }?.title, "Pets",
                       "A blank title falls back to the suggested one")
    }

    func testPlanHoldsOnlySelectedRowsAndCarriesExclusions() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await model.toggleExclusion("trip.a", photoId: "a-1")

        await model.write()

        let plan = await fake.writtenPlans.first
        XCTAssertEqual(plan?.items.count, 3)
        XCTAssertNil(plan?.items.first { $0.groupKey == "smartCategory.nature" }, "Complete rows are never written")
        let trip = plan?.items.first { $0.groupKey == "trip.a" }
        XCTAssertEqual(trip?.assetIds, ["a-0", "a-2"])
        XCTAssertEqual(trip?.excludedIds, ["a-1"])
    }

    func testUseFolderFollowsTheTwoNewAlbumRule() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        XCTAssertEqual(model.newAlbumCount, 3)
        XCTAssertTrue(model.useFolder, "Three new albums default the folder on")

        model.toggleSelection("trip.a")
        model.toggleSelection("smartCategory.pets")
        XCTAssertEqual(model.newAlbumCount, 1)
        XCTAssertFalse(model.useFolder, "One new album defaults the folder off")

        model.folderOverride = true
        XCTAssertTrue(model.useFolder, "An explicit choice wins over the default")
    }

    func testExclusionReducesTheCount() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        XCTAssertEqual(model.proposals.first { $0.id == "trip.a" }?.addCount, 3)

        await model.toggleExclusion("trip.a", photoId: "a-0")
        XCTAssertEqual(model.proposals.first { $0.id == "trip.a" }?.addCount, 2)
        XCTAssertEqual(model.addedPhotoCount, 2 + 2 + 2, "Selected rows total the recounted adds")

        await model.toggleExclusion("trip.a", photoId: "a-0")
        XCTAssertEqual(model.proposals.first { $0.id == "trip.a" }?.addCount, 3)
    }

    func testExcludingEveryPhotoMakesTheRowNotSelectable() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        for id in OrganizeFixtures.ids("f", 2) {
            await model.toggleExclusion("smartCategory.food", photoId: id)
        }
        let food = model.proposals.first { $0.id == "smartCategory.food" }
        XCTAssertEqual(food?.addCount, 0)
        XCTAssertEqual(food?.isSelected, false)
    }

    func testRetargetUpdatesTheRow() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()

        // album-2 is free. album-1 belongs to the Nature row, which the next test covers.
        let error = await model.choose(.existing(albumId: "album-2", title: "Lisbon 2023"), for: "trip.a")
        XCTAssertNil(error)

        let row = model.proposals.first { $0.id == "trip.a" }
        XCTAssertEqual(row?.target, .existing(albumId: "album-2", title: "Lisbon 2023"))
        XCTAssertEqual(row?.targetReason, .overlap)
        XCTAssertEqual(row?.title, "Lisbon", "A retarget keeps the title the user may have edited")
        XCTAssertEqual(row?.isSelected, true)
    }

    func testRetargetToCompleteAlbumDeselectsTheRow() async {
        // The album already holds every photo of the candidate, so the row becomes complete.
        let full = OrganizeFixtures.candidate(key: "x", title: "X", ids: OrganizeFixtures.ids("a", 3))
        let service = FakeOrganizeService(
            proposals: [OrganizeFixtures.proposal(full)],
            albumMembers: ["album-9": Set(OrganizeFixtures.ids("a", 3))])
        let model = makeModel(service, candidates: [full])
        await model.load()
        XCTAssertEqual(model.selectedCount, 1)

        _ = await model.choose(.existing(albumId: "album-9", title: "Full"), for: "x")
        XCTAssertEqual(model.proposals.first?.addCount, 0)
        XCTAssertEqual(model.proposals.first?.isSelected, false)
    }

    func testPickedAlbumIdMapsToItsTitle() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        // album-1 belongs to the Nature row, so the Lisbon row's picker leaves it out.
        let albums = await model.pickerAlbums(for: "trip.a")
        XCTAssertEqual(albums.map(\.id), ["album-2"])
        let natureAlbums = await model.pickerAlbums(for: "smartCategory.nature")
        XCTAssertEqual(natureAlbums.map(\.id), ["album-1", "album-2"])

        let error = await model.chooseExistingAlbum("album-2", for: "trip.a")
        XCTAssertNil(error)
        XCTAssertEqual(model.proposals.first { $0.id == "trip.a" }?.target,
                       .existing(albumId: "album-2", title: "Lisbon 2023"))
    }

    func testDismissRemovesTheRowAndTellsTheService() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()

        await model.dismiss("smartCategory.pets")

        XCTAssertNil(model.proposals.first { $0.id == "smartCategory.pets" })
        let dismissed = await fake.dismissedIds
        XCTAssertEqual(dismissed, ["smartCategory.pets"])
    }

    // MARK: Confirm counts

    func testConfirmCountsSplitNewAndExistingAlbums() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        _ = await model.choose(.existing(albumId: "album-2", title: "Lisbon 2023"), for: "smartCategory.food")

        XCTAssertEqual(model.newAlbumCount, 2)
        XCTAssertEqual(model.existingAlbumCount, 1)
        XCTAssertEqual(model.addedPhotoCount, 3 + 2 + 2)
        XCTAssertTrue(model.defaultUseFolder, "Two new albums default the folder on")
    }

    // MARK: Write, progress and result

    func testWriteShowsProgressThenResult() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await fake.holdWrites()

        let task = Task { await model.write() }
        await waitFor(model, .writing)
        XCTAssertNil(model.undoPreview, "Undo is offered only after the run")

        await fake.releaseWrite()
        await task.value

        guard case .result(let result) = model.phase else {
            return XCTFail("Expected a result, got \(model.phase)")
        }
        XCTAssertEqual(result.createdAlbums, 3)
        XCTAssertEqual(result.addedPhotos, 3 + 2 + 2)
        XCTAssertEqual(model.writeFraction, 1, accuracy: 0.0001)
        XCTAssertNotNil(model.undoPreview)
    }

    func testWriteFailureReturnsToReviewWithAMessage() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await fake.failWrites(with: BoomError())

        await model.write()

        XCTAssertEqual(model.phase, .review)
        XCTAssertEqual(model.errorMessage, "Boom")
    }

    func testStopIsRecordedWhileWriting() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await fake.holdWrites()

        let task = Task { await model.write() }
        await waitFor(model, .writing)
        await model.requestStop()
        XCTAssertTrue(model.isStopRequested)
        let stops = await fake.stopRequestCount
        XCTAssertEqual(stops, 1)

        await fake.releaseWrite()
        await task.value
    }

    func testRetryFailedWritesOnlyTheFailedRowsAndMergesTheCounts() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await fake.setFailingKeys(["smartCategory.pets"])

        await model.write()
        guard case .result(let first) = model.phase else { return XCTFail("Expected a result") }
        XCTAssertEqual(first.failedGroups, [OrganizeFailedGroup(key: "smartCategory.pets", title: "Pets")])

        await fake.setFailingKeys([])
        await model.retryFailed()

        let plans = await fake.writtenPlans
        XCTAssertEqual(plans.count, 2)
        XCTAssertEqual(plans.last?.items.map(\.title), ["Pets"])
        guard case .result(let merged) = model.phase else { return XCTFail("Expected a result") }
        XCTAssertEqual(merged.createdAlbums, 3, "The Pets album made in the first run is reused, not counted twice")
        XCTAssertTrue(merged.failedGroups.isEmpty)
    }

    // MARK: Undo

    func testUndoFlowConfirmsThenReportsTheResult() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await model.write()
        let preview = model.undoPreview
        XCTAssertNotNil(preview)
        XCTAssertFalse(model.undoAlertMessage.isEmpty)

        model.isConfirmingUndo = true
        model.isConfirmingUndo = false
        guard case .result = model.phase else { return XCTFail("Cancel keeps the result") }
        XCTAssertNotNil(model.undoPreview)

        model.isConfirmingUndo = true
        await model.undo()
        XCTAssertFalse(model.isConfirmingUndo)
        XCTAssertNil(model.undoPreview)
        guard case .undone(let undone) = model.phase else { return XCTFail("Expected the undone state") }
        XCTAssertEqual(undone.photosRemoved, preview?.photosToRemove)
        XCTAssertEqual(undone.albumsDeleted, preview?.albumsToDelete)
    }

    func testUndoFailureKeepsTheResultAndShowsTheError() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await model.write()
        await fake.failUndo(with: BoomError())

        await model.undo()

        XCTAssertEqual(model.errorMessage, "Boom")
        guard case .result = model.phase else { return XCTFail("A failed undo keeps the result") }
    }

    func testRetryAddsToTheAlbumTheFirstRunMadeInTheSameJournalRun() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await fake.setFailingKeys(["smartCategory.pets"])

        await model.write()
        guard case .result(let first) = model.phase else { return XCTFail("Expected a result") }
        XCTAssertEqual(first.createdAlbumIds["smartCategory.pets"], "album-smartCategory.pets")

        await fake.setFailingKeys([])
        await model.retryFailed()

        let plans = await fake.writtenPlans
        XCTAssertEqual(plans.last?.continuesRunId, first.runId)
        XCTAssertEqual(plans.last?.items.map(\.target), [.existing(albumId: "album-smartCategory.pets", title: "Pets")])
    }

    func testAnAlbumAnotherRowUsesIsRefusedAndLeftOutOfThePicker() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()

        // The Nature row already uses album-1.
        let error = await model.chooseExistingAlbum("album-1", for: "trip.a")
        XCTAssertEqual(error, "Another album in this review already uses this album.")
        XCTAssertEqual(model.proposals.first { $0.id == "trip.a" }?.target, .newAlbum)
        let picked = await model.pickerAlbums(for: "trip.a")
        XCTAssertEqual(picked.map(\.id), ["album-2"])
    }

    func testPrepareUndoReadsThePreviewNowAndOpensTheAlertOnlyWhenThereIsOne() async {
        let (fake, candidates) = sampleSet()
        let model = makeModel(fake, candidates: candidates)
        await model.load()
        await model.write()
        await fake.setUndoPreview(nil)

        await model.prepareUndo()
        XCTAssertFalse(model.isConfirmingUndo)
        XCTAssertNil(model.undoPreview)

        let fresh = OrganizeUndoPreview(runId: UUID(), photosToRemove: 7, albumsUpdated: 1,
                                        albumsToDelete: 0, albumsKept: 1)
        await fake.setUndoPreview(fresh)
        await model.prepareUndo()
        XCTAssertTrue(model.isConfirmingUndo)
        XCTAssertEqual(model.undoPreview, fresh)
    }

    func testOutcomeTellsDeclinedStoppedAndPartialFailureApart() {
        func result(stopped: Bool = false, declined: Bool = false,
                    failed: [OrganizeFailedGroup] = []) -> OrganizeRunResult {
            OrganizeRunResult(runId: UUID(), createdAlbums: 0, updatedAlbums: 0, addedPhotos: 0,
                              failedGroups: failed, skippedMissing: 0,
                              wasStopped: stopped, wasDeclined: declined)
        }
        XCTAssertEqual(OrganizeText.outcome(result()), .success)
        XCTAssertEqual(OrganizeText.outcome(result(stopped: true)), .stopped)
        XCTAssertEqual(OrganizeText.outcome(result(stopped: true, declined: true)), .declined)
        XCTAssertEqual(OrganizeText.outcome(result(failed: [OrganizeFailedGroup(key: "k", title: "T")])),
                       .partialFailure)
    }
}
