import SwiftData
import SwiftUI
import XCTest
@testable import Tidybyte

@MainActor
final class CompressionPresentationTests: XCTestCase {
    private func container() throws -> ModelContainer {
        let schema = Schema([CompressionRecord.self])
        return try ModelContainer(for: schema, configurations: [ModelConfiguration(schema: schema, isStoredInMemoryOnly: true)])
    }

    @Observable fileprivate final class Input {
        var locale = Locale(identifier: "en")
    }

    private struct MountedHistory: View {
        let history: CompressionHistoryView
        let input: Input

        var body: some View {
            // Same pair `RootLanguageEnvironment` sets; the view reads `formattingLocale`.
            history.environment(\.locale, input.locale).environment(\.formattingLocale, input.locale)
        }
    }

    func testMountedHistoryRefreshesConcretePresetLabelsOnLocaleChanges() async throws {
        let previous = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(previous) }
        LanguagePreferenceStore.save(.english)
        let store = try container()
        let labels = ["still": "Still image", "balanced": "Balanced"]
        for preset in labels.keys {
            store.mainContext.insert(CompressionRecord(assetLocalIdentifier: preset, originalSizeBytes: 80,
                                                       compressedSizeBytes: 30, exportPreset: preset,
                                                       mediaType: preset == "still" ? "livePhoto" : "photo"))
        }
        try store.mainContext.save()
        var displayed: [String: String] = [:]
        let history = CompressionHistoryView { id in
            let text = CompressionHistoryView.presetLabel(id)
            displayed[id] = text
            return text
        }
        let input = Input()
        let content = MountedHistory(history: history, input: input).modelContainer(store)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: content)
        window.isHidden = false
        defer { window.isHidden = true }

        for language: AppLanguage in [.english, .german, .japanese, .english] {
            LanguagePreferenceStore.save(language)
            input.locale = Locale(identifier: language.rawValue)
            let expected = labels.mapValues { L10n.string($0, language: language) }
            let clock = ContinuousClock()
            let deadline = clock.now.advanced(by: .seconds(4))
            while displayed != expected, clock.now < deadline {
                window.layoutIfNeeded()
                try await Task.sleep(for: .milliseconds(15))
            }
            XCTAssertEqual(displayed, expected, language.rawValue)
        }
    }

    func testBatchReportsEveryTerminalLoadAndExportFailureExactlyOnce() async throws {
        let active = CompressionSession.isAppActive
        CompressionSession.isAppActive = { true }
        defer { CompressionSession.isAppActive = active }
        let store = try container()
        let ids = ["load", "export", "skip"]
        for mask in 0..<4 {
            var reports: [String: [String]] = [:]
            var rows: [String: String] = [:]
            let result = await CompressionBatchRunner.run(
                title: "Fixture", selected: Set(ids), fileSizes: [:],
                indexById: Dictionary(uniqueKeysWithValues: ids.enumerated().map { ($1, $0) }),
                alreadyCompletedIds: [], isCancelled: { false }, isSizeUnknown: { _ in false }, modelContext: store.mainContext,
                handlers: .init(setState: { index, state in
                    if case .failed(let detail) = state { rows[ids[index]] = detail }
                }, setPhase: { _ in }, reportFailure: { id, error in reports[id, default: []].append(error.localizedDescription) }),
                execute: { id, _, _ in
                    if id == "load", mask & 1 != 0 {
                        throw try XCTUnwrap(VideoCompressionService.loadError(for: .failed("fixture load error")))
                    }
                    if id == "export", mask & 2 != 0 {
                        throw VideoCompressionService.exportFailure(for: NSError(domain: "fixture export error", code: 7))
                    }
                    return .skipped
                })
            let expected = Set(ids.prefix(2).enumerated().compactMap { index, id in mask & (1 << index) != 0 ? id : nil })
            XCTAssertEqual(Set(reports.keys), expected)
            XCTAssertEqual(result.summary.failed, expected.count)
            for id in expected {
                let detail = try XCTUnwrap(rows[id])
                XCTAssertEqual(reports[id], [detail])
                XCTAssertTrue(detail.contains("fixture " + id + " error"))
            }
        }
    }
}
