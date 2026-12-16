import Foundation

/// Replaces template titles with on-device model titles where the model is
/// available and its output passes `TitleValidator`. Templates stay the default.
///
/// Never throws. A failure, a timeout or a rejected title keeps the template.
actor AlbumTitleSuggester {
    /// Model calls per run. Cache hits do not count.
    static let maxModelCalls = 12
    static let defaultTimeBudget: Duration = .seconds(3)
    /// Only these kinds get free-form titles. The others keep fixed names.
    static let refinedKinds: Set<OrganizeKind> = [.trip, .event, .thing, .activity]
    private static let cacheVersion = 1

    /// Raw model output by facts key. Every use validates it again, because
    /// the existing titles change between runs.
    private struct TitleCache: Codable {
        var version = AlbumTitleSuggester.cacheVersion
        var modelVersion: String
        var titles: [String: String] = [:]
    }

    private let generator: any AlbumTitleGenerating
    private let language: AppLanguage
    private let cacheURL: URL?
    private let timeBudget: Duration
    private var cacheLoaded = false
    private var cacheWritable = true
    private var cache: [String: String] = [:]

    init(generator: any AlbumTitleGenerating, language: AppLanguage, cacheURL: URL? = nil,
         timeBudget: Duration = AlbumTitleSuggester.defaultTimeBudget) {
        self.generator = generator
        self.language = language
        self.cacheURL = cacheURL
        self.timeBudget = timeBudget
    }

    /// The app's instance: the on-device model when present, and the title cache
    /// in `Application Support/Organize/titles.json`.
    static func live(language: AppLanguage = AppLanguage.effective()) -> AlbumTitleSuggester {
        let directory = URL.applicationSupportDirectory.appending(path: "Organize", directoryHint: .isDirectory)
        return AlbumTitleSuggester(generator: liveGenerator(), language: language,
                                   cacheURL: directory.appending(path: "titles.json"))
    }

    private static func liveGenerator() -> any AlbumTitleGenerating {
        #if canImport(FoundationModels)
        if #available(iOS 26, *) { return FoundationAlbumTitleGenerator() }
        #endif
        return NoAlbumTitleGenerator()
    }

    /// `candidates` with refined titles where possible, in the same order.
    /// `existingTitles` are the titles of albums already in the library.
    func suggest(for candidates: [OrganizeCandidate], existingTitles: [String]) async -> [OrganizeCandidate] {
        guard await generator.canGenerate(in: language) else { return candidates }
        let deadline = ContinuousClock.now.advanced(by: timeBudget)
        loadCacheIfNeeded()

        var titles = candidates.map(\.title)
        var seen: [String: String] = [:]
        var calls = 0
        for index in candidates.indices where Self.refinedKinds.contains(candidates[index].kind) {
            guard !Task.isCancelled else { break }
            let candidate = candidates[index]
            let key = Self.factsKey(candidate, language: language)
            var found = cache[key]
            if found == nil, calls < Self.maxModelCalls, ContinuousClock.now < deadline {
                calls += 1
                found = await generate(Self.brief(for: candidate, language: language), until: deadline)
            }
            guard let raw = found else { continue }
            seen[key] = raw
            // Every other proposal's current title, plus the existing albums. Never this candidate's own template.
            let others = existingTitles + titles.enumerated().filter { $0.offset != index }.map(\.element)
            if let accepted = TitleValidator.accept(raw, facts: candidate.facts, taken: others) {
                titles[index] = accepted
            }
        }
        persist(seen)
        return zip(candidates, titles).map { candidate, title in
            var refined = candidate
            refined.title = title
            return refined
        }
    }

    /// One model call, abandoned at `deadline`. Returns nil on failure or timeout.
    ///
    /// shortcut: a model that ignores cancellation delays the return until it
    /// finishes, because a task group waits for its children. The Apple model
    /// honors cancellation.
    private func generate(_ brief: AlbumTitleBrief, until deadline: ContinuousClock.Instant) async -> String? {
        let source = generator
        let lang = language
        return await withTaskGroup(of: String?.self) { group in
            group.addTask { try? await source.title(for: brief, in: lang) }
            group.addTask {
                try? await Task.sleep(until: deadline, clock: .continuous)
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first
        }
    }

    private func loadCacheIfNeeded() {
        guard !cacheLoaded else { return }
        cacheLoaded = true
        guard let cacheURL else { return }
        switch OrganizeFile.load(TitleCache.self, from: cacheURL, version: Self.cacheVersion) {
        case .loaded(let stored) where stored.modelVersion == generator.modelVersion:
            cache = stored.titles
        case .loaded, .empty:
            break
        case .newerVersion:
            // Written by a newer app: read nothing, overwrite nothing.
            cacheWritable = false
        }
    }

    /// Keeps only this run's entries, so the file does not grow without limit.
    private func persist(_ titles: [String: String]) {
        guard cacheWritable, titles != cache else { return }
        cache = titles
        guard let cacheURL else { return }
        let document = TitleCache(modelVersion: generator.modelVersion, titles: titles)
        guard let data = try? JSONEncoder().encode(document) else { return }
        try? FileManager.default.createDirectory(at: cacheURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? OrganizeFile.atomicWrite(data, cacheURL)
    }

    // MARK: - Inputs

    static func brief(for candidate: OrganizeCandidate, language: AppLanguage) -> AlbumTitleBrief {
        let facts = candidate.facts
        let days = [facts.firstDate, facts.lastDate].compactMap { $0.map { LocalDay.of($0, in: .gmt).day } }
        var span: String?
        if let first = days.min(), let last = days.max() {
            span = PlaceTitles.span(first, last, locale: Formatters.locale(for: language))
        }
        return AlbumTitleBrief(
            kind: candidate.kind,
            placeName: facts.placeName,
            dateSpan: span,
            labels: facts.topLabels.prefix(3).map { $0.replacingOccurrences(of: "_", with: " ") },
            photoCount: candidate.assetIds.count)
    }

    /// A stable key for everything that shapes a title. The count is bucketed in 20% steps,
    /// so a small change in size keeps the cached title.
    static func factsKey(_ candidate: OrganizeCandidate, language: AppLanguage) -> String {
        let facts = candidate.facts
        let dates = [facts.firstDate, facts.lastDate].map { date in
            date.map { LocalDay.iso(LocalDay.of($0, in: .gmt).day) } ?? "-"
        }
        let parts = [candidate.kind.rawValue, candidate.key, facts.placeName ?? "", dates.joined(separator: ".."),
                     facts.topLabels.joined(separator: ";"), String(countBucket(candidate.assetIds.count)),
                     language.rawValue]
        return PlaceTitles.stableHash(parts.joined(separator: "|"))
    }

    static func countBucket(_ count: Int) -> Int {
        Int((log(Double(max(count, 1))) / log(1.2)).rounded(.down))
    }
}
