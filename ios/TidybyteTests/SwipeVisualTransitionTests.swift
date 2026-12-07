import Observation
import SwiftData
import SwiftUI
import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class SwipeVisualTransitionTests: XCTestCase {
    @Observable fileprivate final class Progress {
        var index = 0
    }

    private struct ProgressSample: UIViewRepresentable {
        let index: Int
        let read: (Int, Animation?) -> Void
        func makeUIView(context: Context) -> UIView { UIView() }
        func updateUIView(_ uiView: UIView, context: Context) { read(index, context.transaction.animation) }
    }

    private struct ProgressHost: View {
        let progress: Progress
        let reduced: Bool
        let read: (Int, Animation?) -> Void

        var body: some View {
            ProgressSample(index: progress.index, read: read)
                .modifier(SwipeProgressAnimation(index: progress.index, reduceMotion: reduced))
        }
    }

    func testProgressTransactionsFollowSystemMotionOnAdvanceAndUndo() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        for reduced in [false, true] {
            let progress = Progress()
            var awaitedIndex = 0
            var sample: XCTestExpectation? = XCTestExpectation(description: "Initial progress installed")
            let initial = try XCTUnwrap(sample)
            let host = ProgressHost(progress: progress, reduced: reduced) { index, animation in
                guard index == awaitedIndex, let expectation = sample else { return }
                if expectation !== initial {
                    XCTAssertEqual(animation, reduced ? .easeInOut(duration: 0.01) : .smooth)
                }
                sample = nil
                expectation.fulfill()
            }
            let window = UIWindow(windowScene: scene)
            window.rootViewController = UIHostingController(rootView: host)
            window.isHidden = false
            defer { window.isHidden = true }
            guard await XCTWaiter.fulfillment(of: [initial], timeout: 5) == .completed else {
                return XCTFail("Missing initial transaction")
            }
            for index in [1, 2, 1, 0] {
                let next = XCTestExpectation(description: "Progress changed to \(index)")
                awaitedIndex = index
                sample = next
                progress.index = index
                guard await XCTWaiter.fulfillment(of: [next], timeout: 5) == .completed else {
                    return XCTFail("Missing transaction for \(index), reduced \(reduced)")
                }
            }
        }
    }

    func testCelebrationRoutesEveryWidthAndFittedCapabilityOnShowAndDismiss() {
        typealias Presentation = HappyPathCelebrationModifier.Presentation
        for width in [UserInterfaceSizeClass.regular, .compact, nil] {
            for fitted in [false, true] {
                for visible in [false, true, false] {
                    let result = Presentation(visible: visible, width: width, supportsFitted: fitted)
                    if visible {
                        XCTAssertEqual(result, width == .regular && !fitted ? .overlay : .sheet)
                    } else {
                        XCTAssertEqual(result, .hidden)
                    }
                }
            }
        }
    }

    private func asset(_ id: String) -> AssetSummary {
        AssetSummary(id: id, mediaType: .photo, creationDate: nil, modificationDate: nil,
                     pixelWidth: 1, pixelHeight: 1, duration: 0, fileSize: 10, filename: nil,
                     isFavorite: false, isBurst: false, burstIdentifier: nil, isLivePhoto: false,
                     isScreenshot: false, isLocallyAvailable: true)
    }

    func testParkedAlbumFliesOnceOnlyAfterItLeavesTheVisibleDeck() throws {
        let a = asset("a"), b = asset("b")
        for reduced in [false, true] {
            for before in [[a], [a, b], [b, a]] {
                for after in [[b], []] {
                    let flights = SwipeDeckFlights()
                    flights.pendingAlbum = a
                    var completions: [() -> Void] = []
                    func change(_ visible: [AssetSummary]) {
                        flights.cardsChanged(visible: visible, reduced: reduced, distance: 520) { animation, changes, finish in
                            let fling = Animation.interpolatingSpring(duration: 0.35, bounce: 0, initialVelocity: 0)
                            XCTAssertEqual(animation, reduced ? SwipeMotionStyle.fade : fling)
                            changes()
                            completions.append(finish)
                        }
                    }
                    change(before)
                    XCTAssertTrue(flights.departing.isEmpty)
                    XCTAssertEqual(flights.pendingAlbum?.id, a.id)
                    change(after)
                    change(after)
                    XCTAssertNil(flights.pendingAlbum)
                    XCTAssertEqual(flights.departing.map(\.asset.id), [a.id])
                    let departure = try XCTUnwrap(flights.departing.first)
                    XCTAssertEqual(departure.motion.offset, reduced ? .zero : CGSize(width: 0, height: -520))
                    XCTAssertEqual(completions.count, 1)
                    completions.first?()
                    XCTAssertTrue(flights.departing.isEmpty)
                }
            }
        }
    }

    func testAlbumPickerKeepAndCancelDriveTheVisibleDeparture() throws {
        let schema = Schema([SwipeRecord.self, CompressionRecord.self, StorageSnapshot.self])
        let store = try ModelContainer(for: schema, configurations: [
            ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)
        ])
        for count in [1, 2, 4] {
            for keep in [false, true] {
                let session = SwipeSessionViewModel(filter: .allMedia, photoService: PhotoLibraryService(), modelContext: store.mainContext)
                session.assets = (0..<count).map { asset("photo-\($0)") }
                session.loadDetails = { _ in [:] }
                let flights = SwipeDeckFlights()
                flights.parkForAlbum(in: session)
                XCTAssertTrue(session.showAlbumPicker)
                XCTAssertEqual(flights.pendingAlbum?.id, "photo-0")
                if keep { session.skipKeep() } else { session.cancelPendingKeep() }
                var completions: [() -> Void] = []
                flights.cardsChanged(visible: session.visibleCards, reduced: false, distance: 520) { _, changes, finish in
                    changes()
                    completions.append(finish)
                }
                XCTAssertEqual(session.currentIndex, keep ? 1 : 0)
                XCTAssertEqual(flights.departing.map(\.asset.id), keep ? ["photo-0"] : [])
                XCTAssertEqual(completions.count, keep ? 1 : 0)
                completions.forEach { $0() }
                XCTAssertTrue(flights.departing.isEmpty)
            }
        }
    }

    func testUndoReusesTheReturningFlightAndOldCompletionsCannotRemoveItsReplacement() {
        let a = asset("a"), b = asset("b")
        for reduced in [false, true] {
            for firstFinishes in [false, true] {
                for offset in [CGSize.zero, CGSize(width: -500, height: 12), CGSize(width: 440, height: -8)] {
                    let flights = SwipeDeckFlights()
                    let oldTop = flights.top
                    let flying = CardMotion(offset: offset)
                    let neighbor = CardMotion(offset: CGSize(width: 42, height: 0))
                    flights.start(a, motion: flying)
                    flights.start(b, motion: neighbor)
                    if firstFinishes { flights.finish(flying) }
                    XCTAssertTrue(flights.topMotion(for: a.id) === (firstFinishes ? oldTop : flying))
                    var animations: [Animation] = []
                    flights.cardsChanged(visible: [a, b], reduced: reduced, distance: 520) { animation, changes, _ in
                        animations.append(animation)
                        XCTAssertEqual(flying.offset, offset)
                        changes()
                    }
                    XCTAssertEqual(animations, firstFinishes ? [] : [reduced ? SwipeMotionStyle.fade : .spring(response: 0.35, dampingFraction: 0.8)])
                    XCTAssertTrue(flights.top === (firstFinishes ? oldTop : flying))
                    XCTAssertEqual(flights.top.offset, .zero)
                    XCTAssertEqual(flights.departing.map(\.asset.id), [b.id])
                    XCTAssertEqual(neighbor.offset, CGSize(width: 42, height: 0))
                    let replacement = CardMotion(offset: CGSize(width: 600, height: 0))
                    flights.start(a, motion: replacement)
                    flights.finish(flying)
                    XCTAssertEqual(flights.departing.map(\.asset.id), [b.id, a.id])
                    XCTAssertTrue(flights.departing.last?.motion === replacement)
                }
            }
        }
    }
}
