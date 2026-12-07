import Observation
import SwiftData
import SwiftUI
import UIKit
import XCTest
@testable import Tidybyte

@MainActor
final class SwipeHomeAndRootTests: XCTestCase {
    private func show<V: View>(_ content: V) throws -> UIWindow {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: content)
        window.isHidden = false
        return window
    }

    func testReviewedProgressCountsOnlyDistinctSurvivingAssetsWithinTheCurrentTotal() async {
        let ids = ["a", "b", "c"]
        for recordedMask in 0..<8 {
            let recorded = ids.indices.filter { recordedMask & (1 << $0) != 0 }.map { ids[$0] }
            // A legacy duplicate record must not let the numerator count one photo twice.
            let records = (recorded + recorded.prefix(1)).map { SwipeRecord(assetLocalIdentifier: $0, decision: .kept) }
            for liveMask in 0..<8 {
                let live = Set(ids.indices.filter { liveMask & (1 << $0) != 0 }.map { ids[$0] })
                for total in 0...3 {
                    var lookups = 0
                    let reviewed = await SwipeHomeView.reviewedCount(records: records, total: total) { requested in
                        lookups += 1
                        XCTAssertEqual(Set(requested), Set(recorded))
                        return live.intersection(requested)
                    }
                    XCTAssertEqual(reviewed, min(total, recorded.filter(live.contains).count))
                    XCTAssertEqual(lookups, records.isEmpty ? 0 : 1)
                }
            }
        }
    }

    func testSwipeHomeRefreshesOnceOnAppearanceAndOncePerLibraryGeneration() async throws {
        let monitor = LibraryChangeMonitor()
        var counts: [Int: Int] = [:]
        var appearances = 0
        let refreshed = (0..<4).map { XCTestExpectation(description: "Swipe home refreshed generation \($0)") }
        let view = Color.clear.modifier(SwipeHomeRefresh(selectedRoute: nil, consumePendingFilter: {
            appearances += 1
        }, refreshHomeCounts: {
            let generation = monitor.generation
            counts[generation, default: 0] += 1
            if counts[generation] == 1, refreshed.indices.contains(generation) { refreshed[generation].fulfill() }
        })).environment(monitor)
        let window = try show(view)
        defer { window.isHidden = true }
        for generation in refreshed.indices {
            if generation > 0 { monitor.scheduleGenerationBump() }
            let result = await XCTWaiter.fulfillment(of: [refreshed[generation]], timeout: 5)
            guard result == .completed else { return XCTFail("No refresh for generation \(generation)") }
        }
        XCTAssertEqual(appearances, 1)
        XCTAssertEqual(counts, [0: 1, 1: 1, 2: 1, 3: 1])
    }

    func testUserAndProgrammaticNavigationDetachTheScanAfterStateMutation() async throws {
        for bindingDriven in [true, false] {
            for popsPath in [true, false] {
                let navigation = AppNavigation()
                navigation.selectedTab = .cleanup
                navigation.cleanupPath = [.duplicates]
                let coordinator = ScanSessionCoordinator()
                coordinator.attach(.duplicates)
                coordinator.didStart(ScanRunner())
                let transitions = RootNavigationTransitions(appNavigation: navigation, scanSessionCoordinator: coordinator)
                let appeared = XCTestExpectation(description: "Root observers mounted")
                let window = try show(Color.clear.modifier(transitions).onAppear { appeared.fulfill() })
                defer { window.isHidden = true }
                let mounted = await XCTWaiter.fulfillment(of: [appeared], timeout: 5)
                guard mounted == .completed else { return XCTFail("Root observers did not mount") }

                let changed = XCTestExpectation(description: "Scan detached")
                withObservationTracking {
                    _ = coordinator.session(for: .duplicates)?.isDetached
                } onChange: {
                    changed.fulfill()
                }
                if popsPath {
                    if bindingDriven { transitions.cleanupPathBinding.wrappedValue = [] }
                    else { navigation.cleanupPath = [] }
                    XCTAssertTrue(navigation.cleanupPath.isEmpty)
                } else {
                    if bindingDriven { transitions.tabSelectionBinding.wrappedValue = .storage }
                    else { navigation.selectedTab = .storage }
                    XCTAssertEqual(navigation.selectedTab, .storage)
                }
                XCTAssertEqual(coordinator.session(for: .duplicates)?.isDetached, false,
                               "A binding must leave the transition for the rendered state change")
                let detached = await XCTWaiter.fulfillment(of: [changed], timeout: 5)
                XCTAssertEqual(detached, .completed)
                XCTAssertEqual(coordinator.session(for: .duplicates)?.isDetached, true)
            }
        }
    }

    func testRootLanguageChangesPreserveAChildSwipeSessionAndItsUnsavedMark() async throws {
        let schema = Schema([SwipeRecord.self, SwipeDeckEntry.self])
        let container = try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
        let store = LanguageStore()
        let originalLanguage = store.language
        defer { store.setLanguage(originalLanguage) }
        let languages: [AppLanguage] = [.english, .french, .arabic, .german]
        store.setLanguage(.english)
        let rendered = Dictionary(uniqueKeysWithValues: languages.map {
            ($0.rawValue, XCTestExpectation(description: "Rendered \($0.rawValue)"))
        })
        var seen: [String: SwipeSessionViewModel] = [:]
        let child = ReviewProbe(context: container.mainContext) { code, session in
            guard let event = rendered[code], seen[code] == nil else { return }
            seen[code] = session
            // Resume the driver after UIKit has finished this render.
            DispatchQueue.main.async { event.fulfill() }
        }
        let window = try show(child.modifier(RootLanguageEnvironment(languageStore: store)))
        defer { window.isHidden = true }
        for language in languages {
            store.setLanguage(language)
            window.layoutIfNeeded()
            let observed = await XCTWaiter.fulfillment(of: [try XCTUnwrap(rendered[language.rawValue])], timeout: 5)
            guard observed == .completed else { return XCTFail("No render for \(language.rawValue)") }
            let session = try XCTUnwrap(seen[language.rawValue])
            if language == .english {
                session.assets = [Self.photo()]
                session.swipeLeft()
            }
            XCTAssertTrue(session === seen[AppLanguage.english.rawValue])
            XCTAssertEqual(session.pendingDeletionIds, ["pending-photo"])
            XCTAssertTrue(session.needsDeletionDecision)
        }
    }

    private struct ReviewProbe: UIViewRepresentable {
        @Environment(\.locale) private var locale
        @State private var session: SwipeSessionViewModel
        let rendered: (String, SwipeSessionViewModel) -> Void

        init(context: ModelContext, rendered: @escaping (String, SwipeSessionViewModel) -> Void) {
            _session = State(initialValue: SwipeSessionViewModel(filter: .customAssetIds(["pending-photo"]),
                                                                 photoService: PhotoLibraryService(), modelContext: context))
            self.rendered = rendered
        }

        func makeUIView(context: Context) -> UIView { UIView() }

        func updateUIView(_ view: UIView, context: Context) {
            if let code = locale.language.languageCode?.identifier { rendered(code, session) }
        }
    }

    private static func photo() -> AssetSummary {
        AssetSummary(id: "pending-photo", mediaType: .photo, creationDate: .now, modificationDate: nil,
                     pixelWidth: 1, pixelHeight: 1, duration: 0, fileSize: 10, filename: nil, isFavorite: false,
                     isBurst: false, burstIdentifier: nil, isLivePhoto: false, isScreenshot: false, isLocallyAvailable: true)
    }
}
