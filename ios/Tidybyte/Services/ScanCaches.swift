import Foundation

/// A small least-recently-used cache. The duplicate scan keeps the Vision
/// feature prints of the photos it is comparing in one, so a print is made
/// once for many comparisons while memory stays bounded however large the
/// library is. Capacities are in the hundreds, so a linear eviction is fine.
struct BoundedCache<Key: Hashable, Value> {
    let capacity: Int
    private var storage: [Key: (value: Value, tick: Int)] = [:]
    private var clock = 0

    init(capacity: Int) {
        self.capacity = max(capacity, 1)
    }

    var count: Int { storage.count }

    /// The cached value, marked as just used.
    mutating func value(for key: Key) -> Value? {
        guard let entry = storage[key] else { return nil }
        clock += 1
        storage[key] = (entry.value, clock)
        return entry.value
    }

    mutating func insert(_ value: Value, for key: Key) {
        clock += 1
        storage[key] = (value, clock)
        if storage.count > capacity, let oldest = storage.min(by: { $0.value.tick < $1.value.tick })?.key {
            storage.removeValue(forKey: oldest)
        }
    }

    mutating func removeAll() {
        storage.removeAll()
    }
}

/// Bounds how many photos one anchor of the visual duplicate scan compares
/// against. A photo whose perceptual hash is missing, or sits in a dense bucket
/// (screenshots, dark shots), can have thousands of candidates, and each one
/// costs a thumbnail decode and a Vision feature print.
enum NeighborLimit {
    /// Most photos compared with one anchor. A real duplicate is almost always
    /// among the closest perceptual hashes, and those are kept first.
    static let maxComparisonsPerAnchor = 200

    /// `neighbors` unchanged when it fits. Otherwise the `limit` with the lowest
    /// `rank` (ties by position), back in scan order, so a smaller scan behaves
    /// exactly as before.
    static func prioritized(_ neighbors: [Int], limit: Int, rank: (Int) -> Int) -> [Int] {
        guard limit > 0, neighbors.count > limit else { return neighbors }
        let ranked = neighbors.sorted { lhs, rhs in
            let left = rank(lhs), right = rank(rhs)
            return left != right ? left < right : lhs < rhs
        }
        return ranked.prefix(limit).sorted()
    }
}

/// Perceptual hashes already computed, kept between scans. Phase 1 of the
/// visual duplicate scan loads a thumbnail for every photo only to hash it;
/// a photo that has not changed since never needs that again.
///
/// An entry is valid while the photo's modification date is the one it was
/// hashed with. The file is a cache: losing it costs one full pass.
struct PerceptualHashStore: Sendable {
    static let version = 1

    struct Entry: Sendable, Equatable {
        let modified: Double?
        let hash: UInt64
    }

    private(set) var entries: [String: Entry] = [:]

    init() {}

    /// The stored hash when it describes this version of the photo. A zero hash
    /// means the grid could not be read, so it is never stored or reused.
    func hash(for id: String, modified: Date?) -> UInt64? {
        guard let entry = entries[id], entry.hash != 0,
              Self.same(entry.modified, modified?.timeIntervalSinceReferenceDate) else { return nil }
        return entry.hash
    }

    mutating func record(_ hash: UInt64, for id: String, modified: Date?) {
        guard hash != 0 else { return }
        entries[id] = Entry(modified: modified?.timeIntervalSinceReferenceDate, hash: hash)
    }

    /// Keeps only the ids in `ids`, so photos deleted from the library leave.
    func keeping(_ ids: Set<String>) -> PerceptualHashStore {
        var kept = PerceptualHashStore()
        kept.entries = entries.filter { ids.contains($0.key) }
        return kept
    }

    private static func same(_ saved: Double?, _ current: Double?) -> Bool {
        switch (saved, current) {
        case (nil, nil): true
        case let (saved?, current?): abs(saved - current) < 0.001
        default: false
        }
    }

    // MARK: - File

    private struct File: Codable {
        struct Row: Codable {
            let modified: Double?
            /// Hex: JSON numbers cannot hold every 64-bit value everywhere.
            let hash: String
        }
        let version: Int
        let rows: [String: Row]
    }

    /// Empty when the file is missing, unreadable or from another version.
    static func load(from url: URL) -> PerceptualHashStore {
        var store = PerceptualHashStore()
        guard let data = try? Data(contentsOf: url),
              let file = try? JSONDecoder().decode(File.self, from: data),
              file.version == version else { return store }
        for (id, row) in file.rows {
            if let hash = UInt64(row.hash, radix: 16), hash != 0 {
                store.entries[id] = Entry(modified: row.modified, hash: hash)
            }
        }
        return store
    }

    private static let writeQueue = DispatchQueue(label: "PerceptualHashStore", qos: .utility)

    /// Writes in call order on a private queue, off the caller's thread.
    func save(to url: URL) {
        let file = File(version: Self.version, rows: entries.mapValues {
            File.Row(modified: $0.modified, hash: String($0.hash, radix: 16))
        })
        Self.writeQueue.async {
            do {
                try FileManager.default.createDirectory(
                    at: url.deletingLastPathComponent(), withIntermediateDirectories: true
                )
                try JSONEncoder().encode(file).write(to: url, options: [.atomic])
            } catch {
                // A cache: the next scan hashes again.
            }
        }
    }

    /// Returns once earlier writes are on disk.
    static func flush() async {
        await withCheckedContinuation { continuation in
            writeQueue.async { continuation.resume() }
        }
    }
}
