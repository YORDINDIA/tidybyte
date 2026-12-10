import XCTest
@testable import Tidybyte

/// The compression presets are cached, but they hold localized text, so the
/// cache must follow the app language when it changes while the app runs.
final class LocalizedValueCacheTests: XCTestCase {
    private final class Counter: @unchecked Sendable {
        private let lock = NSLock()
        private var count = 0
        private var key = "en"
        var builds: Int { lock.lock(); defer { lock.unlock() }; return count }
        var language: String { lock.lock(); defer { lock.unlock() }; return key }
        func built() { lock.lock(); count += 1; lock.unlock() }
        func switchLanguage(to value: String) { lock.lock(); key = value; lock.unlock() }
    }

    func testValueIsBuiltOncePerLanguageAndRebuiltWhenTheLanguageChanges() {
        let counter = Counter()
        let cache = LocalizedValueCache<String>(
            build: { counter.built(); return "value-\(counter.language)-\(counter.builds)" },
            language: { counter.language }
        )
        XCTAssertEqual(counter.builds, 0, "nothing is built before the first read")
        XCTAssertEqual(cache.value, "value-en-1")
        XCTAssertEqual(cache.value, "value-en-1")
        XCTAssertEqual(counter.builds, 1)

        counter.switchLanguage(to: "de")
        XCTAssertEqual(cache.value, "value-de-2")
        XCTAssertEqual(cache.value, "value-de-2")
        XCTAssertEqual(counter.builds, 2)

        // Going back builds again: only the latest language is kept.
        counter.switchLanguage(to: "en")
        XCTAssertEqual(cache.value, "value-en-3")
        XCTAssertEqual(counter.builds, 3)
    }

    func testConcurrentReadsBuildOnce() async {
        let counter = Counter()
        let cache = LocalizedValueCache<Int>(build: { counter.built(); return 7 }, language: { "en" })
        await withTaskGroup(of: Int.self) { group in
            for _ in 0..<64 { group.addTask { cache.value } }
            for await value in group { XCTAssertEqual(value, 7) }
        }
        XCTAssertEqual(counter.builds, 1)
    }

    func testPresetsFollowTheAppLanguageAndKeepTheirOrderAndValues() {
        let original = LanguagePreferenceStore.stored()
        defer { LanguagePreferenceStore.save(original) }

        for language in [AppLanguage.english, .french, .german, .english] {
            LanguagePreferenceStore.save(language)
            let video = CompressionPreset.presets
            XCTAssertEqual(video.map(\.id), ["1080p", "720p", "480p"])
            XCTAssertEqual(video.map(\.targetLongestEdge), [1920, 1280, 640])
            XCTAssertEqual(video.map(\.estimatedBitrate), [8_000_000, 4_000_000, 2_000_000])
            XCTAssertEqual(video[0].description, L10n.string("Good quality, moderate savings", language: language))
            XCTAssertEqual(video[2].description, L10n.string("Lower quality, maximum savings", language: language))

            let photo = PhotoCompressionPreset.presets
            XCTAssertEqual(photo.map(\.id), ["high", "balanced", "space"])
            XCTAssertEqual(photo.map(\.maxDimension), [nil, 3024, 2048])
            XCTAssertEqual(photo[0].label, L10n.string("High Quality", language: language))
            XCTAssertEqual(photo[1].description, L10n.string("Resize to 3K, good savings", language: language))
        }
    }

    func testRepeatedReadsReturnTheSameStoredArray() {
        let first = CompressionPreset.presets
        let second = CompressionPreset.presets
        XCTAssertEqual(first.map(\.id), second.map(\.id))
        XCTAssertEqual(first.map(\.description), second.map(\.description))
    }
}
