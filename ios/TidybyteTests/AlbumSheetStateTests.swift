import XCTest
import SwiftUI
import UIKit
@testable import Tidybyte

@MainActor
final class AlbumSheetStateTests: XCTestCase {
    func testAnAlbumEditExcludesEveryOtherTapUntilItFinishes() async throws {
        for initial in AlbumSheetState.Edit.allCases {
            for mask in 0..<8 {
                let state = AlbumSheetState()
                let started = AsyncStream<Void>.makeStream()
                let release = AsyncStream<Void>.makeStream()
                var completed: [AlbumSheetState.Edit] = []
                let pending = try XCTUnwrap(state.perform(initial) {
                    started.continuation.yield(())
                    started.continuation.finish()
                    for await _ in release.stream { break }
                    completed.append(initial)
                })
                let taps: [AlbumSheetState.Edit] = (0..<3).map { mask & (1 << $0) == 0 ? .add : .create }
                func tryOtherTaps() {
                    XCTAssertEqual(state.edit, initial)
                    for tap in taps {
                        XCTAssertNil(state.perform(tap) { completed.append(tap) })
                    }
                }
                tryOtherTaps() // The original button's queued task has not started.
                for await _ in started.stream { break }
                tryOtherTaps()
                release.continuation.finish()
                await pending.value
                XCTAssertNil(state.edit)
                XCTAssertEqual(completed, [initial])
                for tap in taps {
                    let accepted = try XCTUnwrap(state.perform(tap) { completed.append(tap) })
                    await accepted.value
                }
                XCTAssertEqual(completed, [initial] + taps)
            }
        }
    }

    func testAlbumTileOnlyEnablesTapsWhenThePickerIsIdle() async throws {
        struct TileLabel: View {
            @Environment(\.isEnabled) var isEnabled
            let record: (Bool) -> Void
            var body: some View {
                let _ = record(isEnabled)
                Color.blue.frame(width: 32, height: 32)
            }
        }
        for edit: AlbumSheetState.Edit? in [nil, .create, .add] {
            let state = AlbumSheetState()
            let release = AsyncStream<Void>.makeStream()
            let work = edit.flatMap { value in
                state.perform(value) { for await _ in release.stream { break } }
            }
            var observed: [Bool] = []
            let button = AlbumChoiceButton(state: state, action: {}) {
                TileLabel { observed.append($0) }
            }
            XCTAssertNotNil(ImageRenderer(content: button.buttonStyle(.plain)).uiImage)
            XCTAssertEqual(Set(observed), Set([edit == nil]))
            release.continuation.finish()
            await work?.value
        }
    }

    func testAnOpenAlbumSheetReloadsOnEveryPublishedLibraryGeneration() async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        for reason: AlbumListEmptyReason? in [nil, .limitedNoSelection, .limitedCannotUseAlbums] {
            let monitor = LibraryChangeMonitor()
            let loads = (0...3).map { XCTestExpectation(description: "album reload at generation \($0)") }
            var seen = Set<Int>()
            let content = Color.clear.modifier(AlbumSheetReload(emptyReason: reason) {
                let generation = monitor.generation
                if loads.indices.contains(generation), seen.insert(generation).inserted { loads[generation].fulfill() }
            }).environment(monitor)
            let window = UIWindow(windowScene: scene)
            window.rootViewController = UIHostingController(rootView: content)
            window.isHidden = false
            defer { window.isHidden = true }
            for index in loads.indices {
                // PhotoKit coalesces notifications before SwiftUI sees a new
                // generation. Let each reload complete in its own render cycle.
                if index > 0 { monitor.scheduleGenerationBump() }
                let result = await XCTWaiter.fulfillment(of: [loads[index]], timeout: 5)
                guard result == .completed else {
                    XCTFail("Sheet did not reload at generation \(index), empty reason \(String(describing: reason))")
                    return
                }
            }
            XCTAssertEqual(seen, Set(loads.indices))
        }
    }

    func testOlderLoadCannotReplaceNewerAlbums() async {
        let album = AlbumInfo(id: "new", title: "New", count: 1, type: .userAlbum)
        typealias Result = (albums: [AlbumInfo], emptyReason: AlbumListEmptyReason?)
        let results: [Result] = [([], .limitedNoSelection), ([], .accessReturnedNothing), ([album], nil)]
        // Cold presentation, an already-empty sheet, and an already-populated sheet.
        let initial: [Result?] = [nil, results[0], results[2]]
        for previous in initial {
            for latest in results {
                let replies = [results[1], results[0], latest]
                for first in replies.indices {
                    for second in replies.indices where second != first {
                        let third = 3 - first - second
                        let state = AlbumSheetState()
                        if let previous { await state.load { previous } }
                        let releases = replies.map { _ in AsyncStream<Void>.makeStream() }
                        var tasks: [Task<Void, Never>] = []
                        for i in replies.indices {
                            let started = AsyncStream<Bool>.makeStream()
                            tasks.append(Task {
                                defer { started.continuation.finish() }
                                await state.load {
                                    started.continuation.yield(true)
                                    var gate = releases[i].stream.makeAsyncIterator()
                                    _ = await gate.next()
                                    return replies[i]
                                }
                            })
                            var starts = started.stream.makeAsyncIterator()
                            let began = await starts.next()
                            XCTAssertEqual(began, true)
                            XCTAssertEqual(state.isLoading, previous == nil)
                            XCTAssertEqual(state.albums, previous?.albums ?? [])
                            XCTAssertEqual(state.emptyReason, previous?.emptyReason)
                        }
                        var visible = previous
                        for i in [first, second, third] {
                            releases[i].continuation.finish()
                            await tasks[i].value
                            if i == replies.count - 1 { visible = latest }
                            XCTAssertEqual(state.albums, visible?.albums ?? [])
                            XCTAssertEqual(state.emptyReason, visible?.emptyReason)
                            XCTAssertEqual(state.isLoading, visible == nil)
                        }
                    }
                }
            }
        }
    }
}
