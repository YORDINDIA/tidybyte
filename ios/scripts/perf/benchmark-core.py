"""Benchmark the Swift review, burst and duplicate-filter kernels against a Git revision.

Run python3 ios/scripts/perf/benchmark-core.py [review|bursts|hashes|clustered] from
any directory. Requires Git and swiftc. Timings exclude PhotoKit and SwiftUI.
"""
import argparse
from pathlib import Path
import shutil
import statistics
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
SWIPE = "ios/Tidybyte/Features/Swipe/SwipeSessionViewModel.swift"
BURSTS = "ios/Tidybyte/Features/Cleanup/Bursts/BurstCleanerViewModel.swift"
DUPLICATES = "ios/Tidybyte/Services/DuplicateDetectionService.swift"


def method(source, signature):
    start = source.index(f"    {signature}(")
    return source[start:source.index("\n    }", start) + len("\n    }")]


def build(directory, revision):
    def read(path):
        if revision is None:
            return (REPO / path).read_text()
        return subprocess.check_output(["git", "show", f"{revision}:{path}"], cwd=REPO, text=True)

    # Use the actual methods in the chosen checkout. Drop the CGImage adapter
    # so the two CPU workloads can run on machines without an Apple SDK.
    review = method(read(SWIPE), "func applyDeletionReview")
    burst = method(read(BURSTS), "static func preservingManualBests")
    source = read(DUPLICATES)
    index = source[source.index("struct PairKey:"):source.index("struct ProgressStep {")]
    start = index.index("    static func luminanceGrid(")
    index = index[:start] + index[index.index("\n    }", start) + len("\n    }"):]
    kernel = directory / "Kernel.swift"
    kernel.write_text(index + "\nextension Review {\n" + review + "\n}\nextension BurstGroup {\n" + burst + "\n}\n")
    driver = directory / "main.swift"
    shutil.copyfile(HERE / "core-workload.swift", driver)
    exe = directory / ("baseline" if revision else "working")
    subprocess.run(["swiftc", "-O", "-whole-module-optimization", kernel, driver, "-o", exe], check=True)
    return exe


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workload", nargs="?", choices=["review", "bursts", "hashes", "clustered"], default="review")
    parser.add_argument("--baseline", default="80c9db9")
    parser.add_argument("--count", type=int, default=27000)
    parser.add_argument("--manual-percent", type=int, default=25, help="percent of bursts with an explicit keeper")
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()
    if args.count < 1 or args.runs < 1:
        parser.error("count and runs must be positive")
    if not 0 <= args.manual_percent <= 100:
        parser.error("manual-percent must be in [0, 100]")
    with tempfile.TemporaryDirectory() as tmp:
        programs = [build(Path(tmp), args.baseline), build(Path(tmp), None)]
        samples = [[], []]
        signatures = set()
        for run in range(args.runs):
            for i in ([0, 1] if run % 2 == 0 else [1, 0]):
                elapsed, signature = subprocess.check_output(
                    [programs[i], args.workload, str(args.count), str(args.manual_percent)], text=True
                ).split()
                samples[i].append(float(elapsed))
                signatures.add(signature)
        if len(signatures) != 1:
            raise ValueError(f"outputs differed: {signatures}")
        before, after = map(statistics.median, samples)
        print(f"{args.workload}, {args.count} items, {args.runs} runs, result {signatures.pop()}")
        print(f"{args.baseline} median {before:.3f} ms, working median {after:.3f} ms, {before / after:.2f}x")


if __name__ == "__main__":
    main()
