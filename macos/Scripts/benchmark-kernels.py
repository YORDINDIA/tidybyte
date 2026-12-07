"""Benchmark the Mac planner or SQLite folder lookup against the audit baseline.

Run python3 macos/Scripts/benchmark-kernels.py planner|folder from any directory.
The planner benchmark needs swiftc. Both modes require a checkout with Git history.
"""
import argparse
import os
from pathlib import Path
import re
import sqlite3
from statistics import median
import subprocess
from tempfile import TemporaryDirectory
from time import perf_counter_ns

REPO = Path(__file__).resolve().parents[2]
SERVICES = Path("macos/Sources/MacOSCleanerCore/Services")
BASELINE = "80c9db9582027c9842c0a65bb4597dc54c59e225"


def source(name, revision):
    path = SERVICES / name
    if revision is None:
        return (REPO / path).read_text()
    return subprocess.check_output(["git", "show", f"{revision}:{path}"], cwd=REPO, text=True)


def measure(methods, rounds):
    samples = {key: [] for key in methods}
    for index in range(rounds):
        order = list(methods) if index % 2 == 0 else reversed(methods)
        for key in order:
            samples[key].append(methods[key]())
    times = {key: median(values) for key, values in samples.items()}
    print(f"Median of {rounds} rounds: {times['baseline']:.6g} ms baseline, "
          f"{times['current']:.6g} ms current, {times['baseline'] / times['current']:.2f}x")


def benchmark_folder():
    db = sqlite3.connect(":memory:")
    db.executescript("""
        CREATE TABLE file_records (
            id TEXT PRIMARY KEY NOT NULL, scan_session_id TEXT, created_at REAL NOT NULL,
            json TEXT NOT NULL, file_path TEXT
        );
        CREATE INDEX idx_file_records_file_path ON file_records(file_path);
        CREATE INDEX idx_file_records_created_at ON file_records(created_at);
        CREATE INDEX idx_file_records_scan_session_id ON file_records(scan_session_id);
    """)
    paths = [f"/Users/sample/Library/Caches/cache-{i // 12}/asset-{i}" for i in range(60_000)]
    db.executemany("INSERT INTO file_records VALUES (?, ?, ?, ?, ?)",
                   ((str(i), "scan", i % 137, path, path) for i, path in enumerate(paths)))
    db.commit()
    prefix = "/Users/sample/Library/Caches/cache-2327"
    expected = sorted([p for p in paths if p.startswith(prefix + "/")],
                      key=lambda p: int(p.rsplit("-", 1)[1]) % 137)

    def run(sql, arguments):
        start = perf_counter_ns()
        for _ in range(10):
            result = [row[0] for row in db.execute(sql, arguments)]
            assert result == expected
        return (perf_counter_ns() - start) / 10_000_000  # ms per query

    before = source("SQLiteStore.swift", BASELINE)
    old = re.search(r'"(SELECT json FROM .*?WHERE file_path = \?[^"]+)"', before)[1]
    old = old.replace(r'\(SQLiteTable.fileRecords.rawValue)', "file_records")
    after = source("SQLiteStore.swift", None)
    subtree = re.search(r'let subtree = "(file_path = [^"]+)"', after)[1]
    statement = re.search(r'"(SELECT json FROM file_records WHERE [^"]+ORDER BY created_at, rowid)"', after)[1]
    current = statement.replace(r'\(condition)', subtree)
    print(f"SQLite {sqlite3.sqlite_version}, warm database, 60,000 rows, {len(expected)} matches")
    measure({"baseline": lambda: run(old, (prefix, prefix + "/%")),
             "current": lambda: run(current, (prefix, prefix + "/", prefix + "0", prefix + "/"))}, 11)


# Only the model fields read by the production estimate are needed on Linux.
MODELS = """
import Foundation
enum FileKind { case directory, package, regularFile }
struct FileRecord {
    let url: URL
    let kind: FileKind
    let sizeBytes: Int64
    let rolledUpItemCount: Int? = nil
}
enum ActionType { case tag, createAlias, createSymlink, moveToTrash }
struct PlannedAction { let actionType: ActionType; let targets: [String] }
"""
WORKLOAD = r"""
extension PlannerAgent {
    static func estimate(_ files: [String: FileRecord]) -> Int64 {
        estimatedReclaimableBytes(for: [PlannedAction(actionType: .moveToTrash, targets: Array(files.keys))], filesByID: files)
    }
}
let count = 5_000
var files: [String: FileRecord] = [:]
for index in 0..<count {
    let dir = URL(fileURLWithPath: "/Users/test/Library/Caches/cache-\(index)", isDirectory: true)
    files["folder-\(index)"] = FileRecord(url: dir, kind: .directory, sizeBytes: 128)
    files["file-\(index)"] = FileRecord(url: dir.appendingPathComponent("data"), kind: .regularFile, sizeBytes: 64)
}
let elapsed = ContinuousClock().measure {
    precondition(PlannerAgent.estimate(files) == Int64(128 * count))
}
let (seconds, attoseconds) = elapsed.components
print(Double(seconds) * 1_000 + Double(attoseconds) / 1e15)
"""


def build_planner(directory, name, revision):
    planner = source("PlannerAgent.swift", revision)
    start = planner.index("    private static let zeroReclaimActions")
    planner = planner[start:planner.index("    private static func sharedTargets", start)]
    size = source("ReclaimableBytes.swift", revision)
    total = ""
    if "    public static func total(" in size:
        start = size.index("    public static func total(")
        total = size[start:size.index("\n    }", start) + len("\n    }")].replace("public static", "static")
    swift = directory / f"{name}.swift"
    swift.write_text(MODELS + source("SortedPathSearch.swift", revision)
                     + "\nenum ReclaimableBytes {\n" + total + "\n}\nenum PlannerAgent {\n"
                     + planner + "}\n" + WORKLOAD)
    binary = directory / name
    subprocess.run(["swiftc", "-O", str(swift), "-o", str(binary)], check=True)
    return lambda: float(subprocess.check_output([str(binary)], text=True,
                                                 env={**os.environ, "SWIFT_DETERMINISTIC_HASHING": "1"}))


def benchmark_planner():
    with TemporaryDirectory() as directory:
        print("10,000 selected records, 5,000 folders and 5,000 children with measured sizes")
        measure({name: build_planner(Path(directory), name, revision)
                 for name, revision in [("baseline", BASELINE), ("current", None)]}, 5)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workload", choices=["folder", "planner"])
    if parser.parse_args().workload == "folder":
        benchmark_folder()
    else:
        benchmark_planner()
