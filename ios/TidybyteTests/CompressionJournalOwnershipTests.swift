import Photos
import SwiftData
import XCTest
@testable import Tidybyte

@MainActor
final class CompressionJournalOwnershipTests: XCTestCase {
    private func store() throws -> ModelContainer {
        let schema = Schema([CompressionRecord.self])
        return try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }

    private func pending(_ id: String, deletesOriginal: Bool, in context: ModelContext) throws -> CompressionRecord {
        let row = try CompressionJournal.beginPending(modelContext: context, mediaType: .photo, assetId: id,
                                                      originalSize: 100, compressedSize: 25, exportPreset: "test",
                                                      deletesOriginal: deletesOriginal)
        CompressionJournal.recordReplacement(row, replacementId: id + "-copy", modelContext: context)
        return row
    }

    func testChangedOrClaimedJournalRowsAreNotRemovedOrSettledFromAnOldLookup() async throws {
        enum Change: CaseIterable { case none, kept, differentCopy, changedIntent, removed, newlyLive }
        enum Boundary: CaseIterable { case lookup, submittedRemoval }
        defer { CleanupLedger.shared.dismissDeletionNotice() }
        for deletesOriginal in [false, true] {
            for boundary in Boundary.allCases {
                for change in Change.allCases {
                    let container = try store()
                    let context = container.mainContext
                    let candidate = try pending("a", deletesOriginal: deletesOriginal, in: context)
                    let id = candidate.persistentModelID
                    _ = try pending("b", deletesOriginal: false, in: context)
                    var owner: CompressionSwap?
                    var changeCalls = 0
                    let targetBusy = boundary == .submittedRemoval && deletesOriginal
                    var submitted: [Set<String>] = []
                    func changeRow() {
                        changeCalls += 1
                        switch change {
                        case .none: break
                        case .kept: CompressionJournal.finalize(candidate, outcome: .kept, modelContext: context)
                        case .differentCopy:
                            CompressionJournal.recordReplacement(candidate, replacementId: "new-copy", modelContext: context)
                        case .changedIntent:
                            candidate.deletesOriginal.toggle()
                            XCTAssertNoThrow(try context.save())
                        case .removed:
                            context.delete(candidate)
                            XCTAssertNoThrow(try context.save())
                        case .newlyLive:
                            do {
                                owner = try CompressionSwap(mediaType: .photo, assetId: "a", originalSize: 100,
                                                            exportPreset: "new", modelContext: context)
                                XCTAssertFalse(targetBusy)
                            } catch {
                                XCTAssertTrue(targetBusy)
                                XCTAssertEqual((error as? POSIXError)?.code, .EBUSY)
                            }
                        }
                    }
                    await CompressionJournal.reconcile(modelContext: context, authorization: .authorized, existingIds: { ids in
                        if boundary == .lookup && changeCalls == 0 { changeRow() }
                        return Set(ids)
                    }, removeAssets: { ids in
                        submitted.append(Set(ids))
                        if boundary == .submittedRemoval { changeRow() }
                        return Set(ids)
                    })
                    let target = deletesOriginal ? "a" : "a-copy"
                    let expected: Set<String> = change == .none || boundary == .submittedRemoval ? [target, "b-copy"] : ["b-copy"]
                    XCTAssertEqual(submitted, [expected], "\(change) at \(boundary)")
                    XCTAssertEqual(changeCalls, 1)
                    let reader = ModelContext(container)
                    let rows = try reader.fetch(FetchDescriptor<CompressionRecord>())
                    XCTAssertEqual(rows.first { $0.assetLocalIdentifier == "b" }?.outcome, "failed")
                    let after = rows.first { $0.persistentModelID == id }
                    switch change {
                    case .none: XCTAssertEqual(after?.outcome, deletesOriginal ? "completed" : "failed")
                    case .kept: XCTAssertEqual(after?.outcome, "kept")
                    case .differentCopy:
                        XCTAssertEqual(after?.outcome, "pending")
                        XCTAssertEqual(after?.replacementAssetLocalIdentifier, "new-copy")
                    case .changedIntent:
                        XCTAssertEqual(after?.outcome, "pending")
                        XCTAssertEqual(after?.deletesOriginal, !deletesOriginal)
                    case .removed: XCTAssertNil(after)
                    case .newlyLive:
                        XCTAssertEqual(after?.outcome, targetBusy ? "completed" : "pending")
                        XCTAssertEqual(CompressionSwap.isLive(assetId: "a"), !targetBusy)
                    }
                    withExtendedLifetime(owner) {}
                }
            }
        }
    }

    func testIndependentContextsAndOverlappingToolLoadsCannotSubmitTheSameRemovalTwice() async throws {
        enum Boundary: CaseIterable { case lookup, submittedRemoval }
        defer { CleanupLedger.shared.dismissDeletionNotice() }
        for boundary in Boundary.allCases {
            for settleElsewhere in [false, true] {
                let container = try store()
                let context = container.mainContext
                let first = try pending("first", deletesOriginal: true, in: context)
                let firstID = first.persistentModelID
                _ = try pending("steady", deletesOriginal: false, in: context)
                var requests: [Set<String>] = []
                var entered = false
                func overlappingLoad() async {
                    guard !entered else { return }
                    entered = true
                    let other = ModelContext(container)
                    do {
                        if settleElsewhere {
                            let row = try XCTUnwrap(other.fetch(FetchDescriptor<CompressionRecord>()).first { $0.persistentModelID == firstID })
                            CompressionJournal.finalize(row, outcome: .kept, modelContext: other)
                        }
                        _ = try pending("new", deletesOriginal: false, in: other)
                    } catch { XCTFail("Could not prepare the overlapping load: \(error)"); return }
                    await CompressionJournal.reconcile(modelContext: other, authorization: .authorized,
                                                       existingIds: { Set($0) }, removeAssets: { ids in
                        requests.append(Set(ids))
                        return Set(ids)
                    })
                }
                await CompressionJournal.reconcile(modelContext: context, authorization: .authorized, existingIds: { ids in
                    if boundary == .lookup { await overlappingLoad() }
                    return Set(ids)
                }, removeAssets: { ids in
                    requests.append(Set(ids))
                    if boundary == .submittedRemoval { await overlappingLoad() }
                    return Set(ids)
                })
                let expectedOuter: Set<String> = settleElsewhere && boundary == .lookup ? ["steady-copy"] : ["first", "steady-copy"]
                XCTAssertEqual(requests, boundary == .lookup ? [["new-copy"], expectedOuter] : [expectedOuter, ["new-copy"]])
                let reader = ModelContext(container)
                let rows = try reader.fetch(FetchDescriptor<CompressionRecord>())
                XCTAssertEqual(rows.first { $0.assetLocalIdentifier == "first" }?.outcome, settleElsewhere ? "kept" : "completed")
                XCTAssertEqual(rows.first { $0.assetLocalIdentifier == "steady" }?.outcome, "failed")
                XCTAssertEqual(rows.first { $0.assetLocalIdentifier == "new" }?.outcome, "failed")
            }
        }
    }

    func testOnlyTheSubmittedPhotoKitTargetIsBusyUntilRemovalReturns() async throws {
        defer { CleanupLedger.shared.dismissDeletionNotice() }
        for deletesOriginal in [false, true] {
            for removed in [false, true] {
                let container = try store()
                let context = container.mainContext
                let row = try pending("original", deletesOriginal: deletesOriginal, in: context)
                let target = deletesOriginal ? "original" : "original-copy"
                let other = deletesOriginal ? "original-copy" : "original"
                func start(_ id: String) throws -> CompressionRecord {
                    try CompressionJournal.beginPending(modelContext: context, mediaType: .photo, assetId: id,
                                                        originalSize: 100, compressedSize: 25, exportPreset: "new")
                }
                var submissions = 0
                await CompressionJournal.reconcile(modelContext: context, authorization: .authorized,
                                                   existingIds: { Set($0) }, removeAssets: { ids in
                    submissions += 1
                    XCTAssertEqual(ids, [target])
                    do {
                        _ = try start(target)
                        XCTFail("Compression started while its source was submitted for removal")
                    } catch {
                        XCTAssertEqual((error as? POSIXError)?.code, .EBUSY)
                    }
                    do { _ = try start(other) } catch { XCTFail("An unrelated source was reserved: \(error)") }
                    return removed ? Set(ids) : []
                })
                XCTAssertEqual(submissions, 1)
                // A declined delete-original choice keeps both. A declined orphan
                // removal remains pending for recovery on the next tool load.
                XCTAssertEqual(row.outcome, deletesOriginal ? (removed ? "completed" : "kept") : (removed ? "failed" : "pending"))
                _ = try start(target)
            }
        }
    }
}
