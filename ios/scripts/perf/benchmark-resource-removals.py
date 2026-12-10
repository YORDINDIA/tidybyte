"""Compare one-at-a-time cache evictions while an older fetch remains open.

Run from any directory with git and swiftc on PATH. Timings include the locked
removals, excluding ID generation, setup, verification, PhotoKit and disk I/O.
"""

import argparse
import os
from pathlib import Path
from statistics import median
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[3]
SERVICE = "ios/Tidybyte/Services/PhotoLibraryService.swift"
WORKLOAD = r"""
let ids = (0..<Int(CommandLine.arguments[1])!).map { "asset-\($0)" }
let cache = ResourceCache()
let stamp = cache.stamp()
let facts = ResourceFacts(fileSize: 7, filename: nil, isLocallyAvailable: true, hasScreenRecordingFilename: false)
_ = cache.resources(id: "retained", modifiedAt: nil, stamp: stamp) { facts }
let start = DispatchTime.now().uptimeNanoseconds
for id in ids { cache.remove([id]) }
let elapsed = DispatchTime.now().uptimeNanoseconds - start
// The held fetch cannot warm a removed item. Its unrelated entry stays warm.
_ = cache.resources(id: ids[0], modifiedAt: nil, stamp: stamp) { facts }
cache.release(stamp)
let fresh = cache.stamp()
var reads: [String] = []
for id in ["retained", ids[0]] {
    _ = cache.resources(id: id, modifiedAt: nil, stamp: fresh) { reads.append(id); return facts }
}
cache.release(fresh)
precondition(reads == [ids[0]])
print(Double(elapsed) / 1_000_000)
"""


def declaration(source, identifier):
    start = source.index(identifier)
    return source[start:source.index("\n}", start) + 2]


def build(directory, revision):
    if revision is None:
        source = (ROOT / SERVICE).read_text()
    else:
        source = subprocess.check_output(["git", "-C", ROOT, "show", f"{revision}:{SERVICE}"], text=True)
    cache = declaration(source, "final class ResourceCache:")
    # Apple unified-logging statements only occur in the disk error paths.
    cache = "\n".join(line for line in cache.splitlines() if "AppLog.photo.error(" not in line)
    facts = declaration(source, "struct ResourceFacts:")
    effects = "enum LibraryChangeEffect { case unaffected, unknown, assets(removedOrChanged: [String]) }"
    swift = directory / "main.swift"
    swift.write_text("\n".join(["import Foundation", facts, effects, cache, WORKLOAD]))
    binary = directory / ("baseline" if revision else "working")
    subprocess.run([os.environ.get("SWIFTC", "swiftc"), "-O", swift, "-o", binary], check=True)
    return binary


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", default="80c9db9")
    parser.add_argument("--count", type=int, default=50_000)
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()
    if args.count < 1 or args.runs < 1:
        parser.error("count and runs must be positive")
    with tempfile.TemporaryDirectory() as tmp:
        programs = [build(Path(tmp), rev) for rev in (args.baseline, None)]
        samples = [[], []]
        for run in range(args.runs):
            for index in ([0, 1] if run % 2 == 0 else [1, 0]):
                samples[index].append(float(subprocess.check_output([programs[index], str(args.count)])))
        before, after = map(median, samples)
        print(f"{args.count} removals, {args.runs} runs, {args.baseline} {before:.3f} ms, working {after:.3f} ms, {before / after:.2f}x")
