"""Replay PR #32's retired Live Photo preview deletion summary on Linux or macOS.

Fetch refs/pull/32/head from origin once. The replay reads two immutable Git
blobs locally, then uses Swift to execute each archived summary with a recorder
in place of SwiftUI. Run with --git-dir PATH to use another object database.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
BLOBS = {
    "before": "257fde96707b0708e15b21d02f98e5908f861ee2",  # 56a7425
    "fixed": "6fe6e8005d5c20985d85b9a8634f1e875f2675da",   # b38fcb1
}
# Record Text initializers. The original Swift condition and interpolation execute
# unchanged. Layout, typography, and accessibility are outside this replay.
RECORDER = """
enum Edge { case horizontal, vertical }
enum Spacing { static let lg = 12, sm = 4 }
enum Color { case destructiveText }
enum Font { case caption; func bold() -> Self { self } }
struct Text {
    init(_ value: String) { print(value) }
    func font(_ font: Font) -> Self { self }
    @discardableResult func foregroundStyle(_ color: Color) -> Self { self }
}
struct CleanupSummaryCard {
    init(icon: Int, tint: Int, headline: Text, subtitle: Text, trailing: () -> Void = {}) { trailing() }
    func padding(_ edge: Edge, _ spacing: Int) -> Self { self }
}
enum CleanupTool { case livePhotos; var icon: Int { 0 }; var color: Int { 0 } }
struct Bytes { let formattedFileSize = "1 MB" }
struct Model { let deletedCount: Int; let items = [0]; let totalSize = Bytes(), estimatedSavings = Bytes() }
"""


def test_archived_live_photo_deleted_count(git_dir):
    code = RECORDER
    for revision, blob in BLOBS.items():
        try:
            source = subprocess.check_output(["git", "--git-dir", git_dir, "cat-file", "blob", blob], text=True)
        except subprocess.CalledProcessError as error:
            raise SystemExit("Fetch the historical blobs once: git fetch --no-tags origin refs/pull/32/head") from error
        header = source.split("private var summaryHeader: some View {", 1)[1].split("\n    }", 1)[0]
        code += f"\nfunc {revision}(_ count: Int) {{\nlet viewModel = Model(deletedCount: count)\n_ = {header.strip()}\n}}\n"
        code += f'for count in 0...256 {{ print("case {revision} " + String(count)); {revision}(count) }}\n'
    with tempfile.TemporaryDirectory() as directory:
        path = Path(directory, "main.swift")
        path.write_text(code)
        output = subprocess.check_output([os.environ.get("SWIFT_EXEC", "swift"), str(path)], text=True)

    cases = {}
    for line in output.splitlines():
        if line.startswith("case "):
            _, revision, number = line.split()
            labels = cases[revision, int(number)] = []
        else:
            labels.append(line)
    for count in range(257):
        old, fixed = cases["before", count], cases["fixed", count]
        assert old and old[0] == "1 Live Photos"
        assert not any(label.startswith("Deleted ") for label in old)
        assert fixed == old + ([f"Deleted {count}"] if count else [])
    print("The old summary omitted all 256 positive counts. The fix shows each count and leaves zero hidden.")

    folder = "ios/Tidybyte/Features/Cleanup/LivePhotos/"
    files = subprocess.check_output(["git", "-C", ROOT, "ls-tree", "-r", "--name-only", "HEAD", folder], text=True).splitlines()
    assert folder + "LivePhotoPreviewView.swift" not in files
    assert folder + "LivePhotoSwipeReview.swift" in files
    print("PR #35 retired the direct-delete preview. Current HEAD uses the swipe conversion review.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--git-dir", default=subprocess.check_output(
        ["git", "-C", ROOT, "rev-parse", "--absolute-git-dir"], text=True).strip())
    test_archived_live_photo_deleted_count(parser.parse_args().git_dir)
