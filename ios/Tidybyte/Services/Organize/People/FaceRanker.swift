import Accelerate
import Foundation

/// Vector math for the People flow: distances to the confirmed faces, and seed
/// groups. Pure functions over flat row-major Float32 arrays.
enum FaceRanker {
    static let dimension = FaceEmbedder.vectorLength
    /// Average-linkage cut on the Euclidean distance. Measured in the spike on
    /// full-image vectors; per-face calibration on a device is still required.
    static let defaultSeedCut: Float = 0.66
    /// Seed clustering looks at this many of the highest-quality faces.
    static let seedInputCap = 3_000
    static let maxSeedGroups = 6
    static let minimumSeedFaces = 4
    /// Candidate rows per matrix product. Bounds the scratch memory.
    private static let blockRows = 1_024

    /// L2 distance from each candidate row to its nearest seed row.
    /// `candidates` holds `count` rows and `seeds` holds `seedCount` rows, each `dimension` values.
    static func nearestSeedDistances(candidates: [Float], count: Int, seeds: [Float], seedCount: Int) -> [Float] {
        guard count > 0 else { return [] }
        guard seedCount > 0 else { return [Float](repeating: .greatestFiniteMagnitude, count: count) }
        let seedsT = transposed(seeds, rows: seedCount)
        let seedNorms = squaredNorms(seeds, rows: seedCount)
        let candidateNorms = squaredNorms(candidates, rows: count)
        var distances = [Float](repeating: 0, count: count)
        var products = [Float](repeating: 0, count: blockRows * seedCount)
        var start = 0
        while start < count {
            let rows = min(blockRows, count - start)
            candidates.withUnsafeBufferPointer { a in
                seedsT.withUnsafeBufferPointer { b in
                    products.withUnsafeMutableBufferPointer { c in
                        vDSP_mmul(a.baseAddress! + start * dimension, 1, b.baseAddress!, 1, c.baseAddress!, 1,
                                  vDSP_Length(rows), vDSP_Length(seedCount), vDSP_Length(dimension))
                    }
                }
            }
            for row in 0..<rows {
                var best = Float.greatestFiniteMagnitude
                for seed in 0..<seedCount {
                    let squared = candidateNorms[start + row] + seedNorms[seed] - 2 * products[row * seedCount + seed]
                    best = min(best, squared)
                }
                distances[start + row] = max(best, 0).squareRoot()
            }
            start += rows
        }
        return distances
    }

    /// Groups of rows that look like one person. Average linkage on the Euclidean
    /// distance, cut at `cut`. Only the `seedInputCap` highest-quality rows are
    /// clustered. Returns at most `maxSeedGroups` groups of at least
    /// `minimumSeedFaces` row indexes, largest first. Each group lists its best face first.
    static func seedGroups(vectors: [Float], qualities: [Float], count: Int, cut: Float = defaultSeedCut) -> [[Int]] {
        let byQuality = (0..<count).sorted { lhs, rhs in
            qualities[lhs] != qualities[rhs] ? qualities[lhs] > qualities[rhs] : lhs < rhs
        }
        let members = Array(byQuality.prefix(seedInputCap))
        let n = members.count
        guard n >= minimumSeedFaces else { return [] }
        var clustered = [Float](repeating: 0, count: dimension * n)
        for (position, row) in members.enumerated() {
            clustered.replaceSubrange(position * dimension..<(position + 1) * dimension,
                                      with: vectors[row * dimension..<(row + 1) * dimension])
        }
        let labels = averageLinkageLabels(pairwise: pairwiseDistances(clustered, rows: n), count: n, cut: cut)

        var groups: [Int: [Int]] = [:]
        for position in 0..<n {
            groups[labels[position], default: []].append(position)
        }
        return groups.values
            .filter { $0.count >= minimumSeedFaces }
            .sorted { lhs, rhs in lhs.count != rhs.count ? lhs.count > rhs.count : lhs[0] < rhs[0] }
            .prefix(maxSeedGroups)
            .map { positions in positions.map { members[$0] } }
    }

    // MARK: - Helpers

    private static func transposed(_ rows: [Float], rows count: Int) -> [Float] {
        var result = [Float](repeating: 0, count: dimension * count)
        for row in 0..<count {
            for d in 0..<dimension {
                result[d * count + row] = rows[row * dimension + d]
            }
        }
        return result
    }

    private static func squaredNorms(_ rows: [Float], rows count: Int) -> [Float] {
        var norms = [Float](repeating: 0, count: count)
        rows.withUnsafeBufferPointer { buffer in
            for row in 0..<count {
                vDSP_svesq(buffer.baseAddress! + row * dimension, 1, &norms[row], vDSP_Length(dimension))
            }
        }
        return norms
    }

    /// Index of pair (i, j), i < j, in the triangular distance array.
    @inline(__always)
    static func pairIndex(_ i: Int, _ j: Int, count n: Int) -> Int {
        i * n - i * (i + 1) / 2 + (j - i - 1)
    }

    /// Triangular array of Euclidean distances between all pairs of `n` rows.
    private static func pairwiseDistances(_ rows: [Float], rows n: Int) -> [Float] {
        let norms = squaredNorms(rows, rows: n)
        let rowsT = transposed(rows, rows: n)
        var distances = [Float](repeating: 0, count: n * (n - 1) / 2)
        var products = [Float](repeating: 0, count: blockRows * n)
        var start = 0
        while start < n {
            let count = min(blockRows, n - start)
            rows.withUnsafeBufferPointer { a in
                rowsT.withUnsafeBufferPointer { b in
                    products.withUnsafeMutableBufferPointer { c in
                        vDSP_mmul(a.baseAddress! + start * dimension, 1, b.baseAddress!, 1, c.baseAddress!, 1,
                                  vDSP_Length(count), vDSP_Length(n), vDSP_Length(dimension))
                    }
                }
            }
            for row in 0..<count {
                let i = start + row
                for j in (i + 1)..<max(i + 1, n) {
                    let squared = norms[i] + norms[j] - 2 * products[row * n + j]
                    distances[pairIndex(i, j, count: n)] = max(squared, 0).squareRoot()
                }
            }
            start += count
        }
        return distances
    }

    /// Average-linkage clusters cut at `cut`, found with the nearest-neighbour chain
    /// (average linkage is reducible, so the chain gives the same merges as the
    /// greedy algorithm). Returns one label per row. A row with no finite distance
    /// to any other row keeps a label of its own.
    static func averageLinkageLabels(pairwise: [Float], count n: Int, cut: Float) -> [Int] {
        var distance = pairwise
        var size = [Int](repeating: 1, count: n)
        var active = [Bool](repeating: true, count: n)
        var merges: [(a: Int, b: Int, height: Float)] = []
        var chain: [Int] = []
        var remaining = n

        func d(_ i: Int, _ j: Int) -> Float {
            distance[pairIndex(min(i, j), max(i, j), count: n)]
        }

        merging: while remaining > 1 {
            if chain.isEmpty, let start = active.firstIndex(of: true) {
                chain.append(start)
            }
            while true {
                let x = chain[chain.count - 1]
                var nearest = -1
                var best = Float.greatestFiniteMagnitude
                if chain.count >= 2 {
                    nearest = chain[chain.count - 2]
                    best = d(x, nearest)
                }
                for k in 0..<n where active[k] && k != x && d(x, k) < best {
                    best = d(x, k)
                    nearest = k
                }
                if nearest < 0 {
                    // Every distance is NaN or infinite. Only a chain of one gets here.
                    active[x] = false
                    remaining -= 1
                    chain.removeAll()
                    continue merging
                }
                if chain.count >= 2 && nearest == chain[chain.count - 2] { break }
                chain.append(nearest)
            }
            let x = chain.removeLast()
            let y = chain.removeLast()
            let a = min(x, y)
            let b = max(x, y)
            merges.append((a, b, d(a, b)))
            for k in 0..<n where active[k] && k != a && k != b {
                let combined = (Float(size[a]) * d(a, k) + Float(size[b]) * d(b, k)) / Float(size[a] + size[b])
                distance[pairIndex(min(a, k), max(a, k), count: n)] = combined
            }
            size[a] += size[b]
            active[b] = false
            remaining -= 1
        }

        var parent = Array(0..<n)
        func root(_ i: Int) -> Int {
            var i = i
            while parent[i] != i {
                parent[i] = parent[parent[i]]
                i = parent[i]
            }
            return i
        }
        for merge in merges where merge.height <= cut {
            parent[root(merge.b)] = root(merge.a)
        }
        return (0..<n).map(root)
    }
}
