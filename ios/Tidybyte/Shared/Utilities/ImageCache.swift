import UIKit

actor ImageCache {
    static let shared = ImageCache()

    /// Eviction state for one asset, read before a load and compared at store
    /// time. `generation` covers global flushes (`removeAll`); `version` covers
    /// this asset's own evictions. Both are needed: scoping edits per-asset is
    /// what keeps an edit of asset B from discarding a perfectly fresh load of
    /// unrelated asset A.
    struct CacheStamp: Sendable, Equatable {
        let generation: Int
        let version: Int
    }

    struct Key: Hashable, Sendable {
        let assetId: String
        let modificationDate: Date?
        var large = false
        var fit = false
        var degraded = false

        var degradedVariant: Self {
            var result = self
            result.degraded = true
            return result
        }

        fileprivate var slot: NSString {
            // Repeated edits replace the same slot instead of accumulating versions.
            "\(assetId)#\(large ? 1 : 0)\(fit ? 1 : 0)\(degraded ? 1 : 0)" as NSString
        }
    }

    private final class Entry {
        let modificationDate: Date?
        let image: UIImage

        init(modificationDate: Date?, image: UIImage) {
            self.modificationDate = modificationDate
            self.image = image
        }
    }

    private let cache = NSCache<NSString, Entry>()
    /// Bumped by `removeAll()` (the memory-warning fallback), which invalidates
    /// every in-flight load.
    private var generation = 0
    /// Per-asset eviction counters, bumped by `removeAllVariants(of:)`. A
    /// single global counter used to make every edit stale every other asset's
    /// in-flight load, so those loads skipped caching and the next scroll
    /// re-fetched from disk for no reason.
    private var versions: [String: Int] = [:]

    init(countLimit: Int = 200, totalCostLimit: Int = 50 * 1024 * 1024) {
        cache.countLimit = countLimit
        cache.totalCostLimit = totalCostLimit
    }

    /// Cache key for a thumbnail. List thumbnails (200 px or less) and large
    /// views (the Compare screen asks for 600 px) use different keys, so a
    /// cached list thumbnail is never upscaled into a large view.
    nonisolated static func key(
        for assetId: String, modificationDate: Date? = nil, size: CGSize, fit: Bool = false
    ) -> Key {
        Key(assetId: assetId, modificationDate: modificationDate, large: max(size.width, size.height) > 200, fit: fit)
    }

    /// Drops every size and quality variant of one asset.
    func removeAllVariants(of assetId: String) {
        for large in [false, true] {
            for fit in [false, true] {
                let key = Key(assetId: assetId, modificationDate: nil, large: large, fit: fit)
                cache.removeObject(forKey: key.slot)
                cache.removeObject(forKey: key.degradedVariant.slot)
            }
        }
        versions[assetId, default: 0] += 1
    }

    /// Current eviction stamp for `assetId`. Read it before a load and pass it
    /// back to `setImage(_:for:ifStamp:)`.
    func stamp(for assetId: String) -> CacheStamp {
        CacheStamp(generation: generation, version: versions[assetId] ?? 0)
    }

    func image(for key: Key) -> UIImage? {
        guard let entry = cache.object(forKey: key.slot),
              entry.modificationDate == key.modificationDate else { return nil }
        return entry.image
    }

    /// Stores the image only when no eviction touched this asset since `stamp`
    /// was read, so pre-edit bytes are never reinserted (E5). Returns whether
    /// it stored.
    @discardableResult
    func setImage(_ image: UIImage, for key: Key, ifStamp stamp: CacheStamp) -> Bool {
        guard generation == stamp.generation,
              (versions[key.assetId] ?? 0) == stamp.version else { return false }
        setImage(image, for: key)
        return true
    }

    func setImage(_ image: UIImage, for key: Key) {
        // Cost ≈ in-memory bytes so `totalCostLimit` binds real memory
        // (200 full 200px thumbnails otherwise pin ~30–60MB with no ceiling).
        // Per-asset worst case is bounded, not 13MB: the large variant is at
        // most ~600×600×4 ≈ 1.4MB, the list variant ~200×200×4 ≈ 160KB, and
        // each has one degraded twin — ≈ 3.1MB per asset worst case, with
        // `totalCostLimit` (50MB) as the global ceiling.
        let scale = image.scale
        let cost = Int(image.size.width * scale * image.size.height * scale * 4)
        cache.setObject(Entry(modificationDate: key.modificationDate, image: image), forKey: key.slot, cost: cost)
        if key.large, !key.degraded {
            var sibling = key
            sibling.large = false
            removeImage(for: sibling)
            removeImage(for: sibling.degradedVariant)
        }
    }

    /// Drops one entry (E4: used to evict a superseded degraded placeholder).
    func removeImage(for key: Key) {
        guard let entry = cache.object(forKey: key.slot),
              entry.modificationDate == key.modificationDate else { return }
        cache.removeObject(forKey: key.slot)
    }

    /// Drops every cached image. Fallback when incremental change details are
    /// unavailable (SHARED-08), and the memory-warning path — per-change
    /// coherence is selective eviction via `removeAllVariants(of:)`, owned by
    /// `PhotoLibraryService.handleLibraryChange`.
    func removeAll() {
        cache.removeAllObjects()
        // Global invalidation: every in-flight load is now stale. The per-asset
        // counters are reset too, so the map cannot grow without bound — the
        // generation check already rejects the pre-flush loads.
        generation += 1
        versions.removeAll()
    }
}
