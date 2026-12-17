import XCTest
@testable import Tidybyte

/// Ranking and seed-group tests on synthetic vectors. No personal photo is used.
final class FaceRankerTests: XCTestCase {
    private let dimension = FaceRanker.dimension

    /// A unit vector along `axis`, plus a tiny deterministic offset per row so no two rows match exactly.
    private func clusterMember(axis: Int, member: Int) -> [Float] {
        var vector = [Float](repeating: 0, count: dimension)
        for d in 0..<dimension {
            vector[d] = Float(sin(Double(member * 773 + d * 131))) * 0.002
        }
        vector[axis] += 1
        return vector
    }

    private func bruteForce(candidates: [Float], count: Int, seeds: [Float], seedCount: Int) -> [Float] {
        (0..<count).map { row in
            var best = Float.greatestFiniteMagnitude
            for seed in 0..<seedCount {
                var sum: Float = 0
                for d in 0..<dimension {
                    let delta = candidates[row * dimension + d] - seeds[seed * dimension + d]
                    sum += delta * delta
                }
                best = min(best, sum.squareRoot())
            }
            return best
        }
    }

    func testBlockedDistancesEqualBruteForce() {
        let count = 2_500
        let seedCount = 5
        let candidates = (0..<count).flatMap { clusterMember(axis: $0 % 9, member: $0) }
        let seeds = (0..<seedCount).flatMap { clusterMember(axis: $0 * 2, member: 10_000 + $0) }

        let blocked = FaceRanker.nearestSeedDistances(candidates: candidates, count: count, seeds: seeds, seedCount: seedCount)
        let expected = bruteForce(candidates: candidates, count: count, seeds: seeds, seedCount: seedCount)

        XCTAssertEqual(blocked.count, count)
        for row in 0..<count {
            // Compare squared distances: the expansion has about 1e-4 error in d², which is large in d only near zero.
            XCTAssertEqual(blocked[row] * blocked[row], expected[row] * expected[row], accuracy: 1e-3, "row \(row)")
        }
    }

    func testRankingOrderFollowsDistance() {
        // Seed is the unit vector on axis 0. A candidate with value t on axis 0 is |t - 1| away.
        let seed = clusterMember(axis: 0, member: 0)
        let values: [Float] = [3, 1, 0, 2.5, 1.1]
        let candidates = values.flatMap { t -> [Float] in
            var row = [Float](repeating: 0, count: dimension)
            row[0] = t
            return row
        }

        let distances = FaceRanker.nearestSeedDistances(candidates: candidates, count: values.count, seeds: seed, seedCount: 1)
        let order = distances.indices.sorted { distances[$0] < distances[$1] }

        XCTAssertEqual(order, [1, 4, 2, 3, 0])
    }

    func testSeedGroupsKeepEachClusterPure() {
        // Two clusters on orthogonal axes, six faces each. Cross-cluster distance is about 1.4, far above the cut.
        var vectors: [Float] = []
        var qualities: [Float] = []
        var clusterOf: [Int] = []
        for cluster in 0..<2 {
            for member in 0..<6 {
                vectors += clusterMember(axis: cluster, member: cluster * 100 + member)
                qualities.append(0.9)
                clusterOf.append(cluster)
            }
        }

        let groups = FaceRanker.seedGroups(vectors: vectors, qualities: qualities, count: qualities.count)

        XCTAssertEqual(groups.count, 2)
        for group in groups {
            let clusters = Set(group.map { clusterOf[$0] })
            XCTAssertEqual(clusters.count, 1, "a group mixes two people: \(group)")
            XCTAssertEqual(group.count, 6)
        }
    }

    func testGroupsNeedAtLeastFourFaces() {
        var vectors: [Float] = []
        for member in 0..<3 {
            vectors += clusterMember(axis: 0, member: member)
        }
        let groups = FaceRanker.seedGroups(vectors: vectors, qualities: [0.9, 0.9, 0.9], count: 3)
        XCTAssertEqual(groups, [])
    }

    func testAtMostSixGroupsAreReturned() {
        var vectors: [Float] = []
        var qualities: [Float] = []
        for cluster in 0..<8 {
            for member in 0..<4 {
                vectors += clusterMember(axis: cluster, member: cluster * 10 + member)
                qualities.append(0.9)
            }
        }
        let groups = FaceRanker.seedGroups(vectors: vectors, qualities: qualities, count: qualities.count)
        XCTAssertEqual(groups.count, FaceRanker.maxSeedGroups)
        XCTAssertTrue(groups.allSatisfy { $0.count >= FaceRanker.minimumSeedFaces })
    }
}
