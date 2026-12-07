"""Check PR #7's burst scan with generated PhotoKit fixtures and real Swift actors.

By default this executes the working tree. Pass a historical
PhotoLibraryService.swift as the positional argument to replay that revision.
Set SWIFTC to choose the compiler.
"""
import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SERVICE = ROOT / "ios/Tidybyte/Services/PhotoLibraryService.swift"

# PhotoKit can return the selected IDs in a different order than requested.
# Give every resource summary read to the actor that actually receives the call.
ADAPTER = r"""
import Foundation

struct PHAsset: Sendable {
    let localIdentifier: String
    let burstIdentifier: String?
    let creationDate: Date?
    @TaskLocal static var library: [Self] = []

    static func fetchAssets(with options: Int) -> PHFetchResult<Self> {
        .init(values: library)
    }
    static func fetchAssets(withLocalIdentifiers ids: [String], options: Int) -> PHFetchResult<Self> {
        .init(values: library.reversed().filter { ids.contains($0.localIdentifier) })
    }
}
typealias AssetSummary = PHAsset
struct PHFetchResult<T: Sendable>: Sendable {
    let values: [T]
    var count: Int { values.count }
    func object(at index: Int) -> T { values[index] }
}
struct UncheckedSendableBox<T: Sendable>: Sendable {
    let value: T
    init(_ value: T) { self.value = value }
}
struct Resources: Sendable { func stamp() -> Int { 0 } }
final class DirectReadCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0
    func record() { lock.withLock { count += 1 } }
    var total: Int { lock.withLock { count } }
    @TaskLocal static var current: DirectReadCounter?
}
"""

WORKER = """
    nonisolated let resources = Resources()
    var reads: [String] = []
    func build(from fetch: UncheckedSendableBox<PHFetchResult<PHAsset>>, excluding: Set<String>,
               sort: Bool, stamp: Int = 0, isFullLibrary: Bool = false) -> [AssetSummary] {
        preconditionIsolated()
        let assets = fetch.value.values.filter { !excluding.contains($0.localIdentifier) }
        reads += assets.map(\\.localIdentifier)
        return assets
    }
}
"""

SERVICE_ADAPTER = """
    let summaryBuilder = SummaryBuilder()
    func allAssetsFetchOptions() -> Int { 0 }
    func retainChangeBaseline(_ fetch: PHFetchResult<PHAsset>, isFullLibrary: Bool = false) {}
    static func makeSummary(from asset: PHAsset) -> AssetSummary {
        DirectReadCounter.current?.record()
        return asset
    }
"""

PROPERTY = r"""
@main struct Property {
    static func main() async {
        var missedWorker = 0
        var wrongGroups = 0
        for mask in 0..<81 {
            var digits = mask
            let assets = [3, 1, 0, 2].map { index in
                let group = [nil, "a", "b"][digits % 3]
                digits /= 3
                return PHAsset(localIdentifier: String(index), burstIdentifier: group,
                               creationDate: index == 0 ? nil : Date(timeIntervalSince1970: Double(index)))
            }
            let service = PhotoLibraryService()
            let directReads = DirectReadCounter()
            let groups = await DirectReadCounter.$current.withValue(directReads) {
                await PHAsset.$library.withValue(assets) { await service.fetchBurstPhotos() }
            }
            let frames = assets.filter { $0.burstIdentifier != nil }
            let expected = Dictionary(grouping: frames, by: { $0.burstIdentifier! })
                .filter { $0.value.count > 1 }.mapValues { $0.map(\.localIdentifier).sorted() }
            if expected != groups.mapValues({ $0.map(\.localIdentifier) }) { wrongGroups += 1 }
            let workerReads = await service.summaryBuilder.reads
            if directReads.total != 0 || workerReads.sorted() != frames.map(\.localIdentifier).sorted() {
                missedWorker += 1
            }
        }
        print("81 burst libraries: \(missedWorker) worker dispatch failures, \(wrongGroups) grouping/order failures")
        if missedWorker != 0 || wrongGroups != 0 { exit(1) }
    }
}
"""


def test_burst_summary_worker_and_group_order(source):
    def declaration(name):
        return re.search(rf"^(?:private )?(?:actor|class) {name} \{{", source, re.M)[0]

    def method(name):
        start = re.search(rf"^    (?:private )?func {name}\(", source, re.M).start()
        end = source.index("\n    }", start) + len("\n    }")
        return source[start:end]

    code = "\n".join([ADAPTER, declaration("SummaryBuilder"), WORKER,
                      "private " + declaration("PhotoLibraryService"), SERVICE_ADAPTER,
                      method("extractSummaries"), method("fetchBurstPhotos"), "}", PROPERTY])
    with tempfile.TemporaryDirectory() as tmp:
        swift = Path(tmp, "Burst.swift")
        swift.write_text(code)
        binary = Path(tmp, "burst")
        subprocess.run([os.environ.get("SWIFTC", "swiftc"), "-parse-as-library", str(swift), "-o", str(binary)], check=True)
        return subprocess.run([str(binary)]).returncode


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("service", nargs="?", type=Path, default=SERVICE)
    raise SystemExit(test_burst_summary_worker_and_group_order(parser.parse_args().service.read_text()))
