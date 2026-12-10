"""Run the Cleanup card and photo filter's Swift presentation logic with recorders.

Use --archive with a Git object database containing refs/pull/{3,22}/head to
replay the exact before/after blobs. Current mode needs only this checkout and
swiftc. SWIFTC can name a specific compiler. No device or Photos access.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
CLEANUP = ROOT / "ios/Tidybyte/Features/Cleanup"
FILES = ("CleanupHomeView.swift", "PhotoCompression/PhotoCompressionPolicy.swift",
         "PhotoCompression/PhotoCompressionView.swift")
BLOBS = {
    "before": ("eb6b87b7ff2414618d085d56dbce03e171867ffd", "1a67322a2800ae0283445ad588072e005282d9a8",
               "cbe20b2420d80538606d3db38e8d8a77726b0a50"),
    "fixed": ("67ba4eeed132c71a2aa88d73e4678a6553d194af", "c0af8015c81644dd04e06f17d1c9bf581a723c84",
              "cfa88997171689a337f68a8e46ae9f6877369eea"),
}


def method(source, start):
    return start + source.split(start, 1)[1].split("\n    }", 1)[0] + "\n    }"


def test_selected_cleanup_card_announces_its_visible_recommendation(home):
    # Replay the chosen-tool calculation, visible badge binding, and button
    # accessibilityLabel. Supply four tool IDs, three in the eligible group.
    start = method(home, "private var startHereTool: CleanupTool?")
    name = "private func accessibilityName("
    helper = method(home, name) if name in home else ""
    badge = next(line.strip() for line in home.splitlines() if line.strip().startswith("cleanupToolCard(info,"))
    label = next(line.strip() for line in home.splitlines() if line.strip().startswith(".accessibilityLabel("))
    return """
typealias CleanupTool = Int
enum CleanupToolCategory { case freeUpSpace; var tools: [Int] { [0, 1, 2] } }
struct CleanupToolInfo {
    let tool: Int, count: Int?
    var name: String { "Tool " + String(tool) }
    var description: String { "Description " + String(tool) }
}
struct Counts { let cards: [CleanupToolInfo]; func info(for tool: Int) -> CleanupToolInfo? { cards[tool] } }
struct Button { func accessibilityLabel(_ name: String) -> String { name } }
enum L10n {
    static var marker = ""
    static func string(_ key: String) -> String { key == "Start here. " ? marker : key }
}
struct Home {
    let viewModel: Counts
    func cleanupToolCard(_ info: CleanupToolInfo, isStartHere: Bool) -> Bool { isStartHere }
""" + start + "\n" + helper + """
    func badge(_ info: CleanupToolInfo) -> Bool {
""" + badge + """
    }
    func label(_ info: CleanupToolInfo) -> String {
        Button()
""" + label + """
    }
}
func testSelectedCleanupCardAnnouncesItsVisibleRecommendation(_ markers: [String]) -> Int {
    let counts: [Int?] = [nil, 0, 1, 3]
    var mismatches = 0
    for first in counts { for second in counts { for third in counts {
        let values = [first, second, third, 100]
        let home = Home(viewModel: Counts(cards: values.enumerated().map { CleanupToolInfo(tool: $0, count: $1) }))
        let best = values.prefix(3).compactMap { $0 }.max() ?? 0
        let marked = home.viewModel.cards.filter(home.badge)
        precondition(marked.count == (best > 0 ? 1 : 0))
        precondition(marked.allSatisfy { $0.tool < 3 && $0.count == best })
        for marker in markers {
            L10n.marker = marker
            for card in home.viewModel.cards {
                let expected = (home.badge(card) ? marker : "") + card.name + ", " + card.description
                if home.label(card) != expected { mismatches += 1 }
            }
        }
    } } }
    return mismatches
}
"""


def test_photo_threshold_agrees_with_empty_explanation_and_filtered_count(policy, view):
    # Keep the original default and the complete selection algorithm. A process
    # argument can override the policy's MB setting to reveal stale literals.
    setting = r"(static let minimum(?:Megabytes|Bytes): Int64 = )(\d+)"
    policy, substitutions = re.subn(setting, r"\1(overrideMB ?? \2)", policy, count=1)
    assert substitutions == 1
    results = re.search(r"\n            (if (?:viewModel\.)?isLoading \{.*?\n            \})\n        \}", view, re.S)[1]
    row = view.split("private var filterRow: some View {", 1)[1]
    text = re.search(r"(Text\(viewModel\.showAllPhotos.*?\))\s*\.font", row, re.S)[1]
    return """
let overrideMB = CommandLine.arguments.count > 2 ? Int64(CommandLine.arguments[2]) : nil
struct AssetSummary { let id: String, fileSize: Int64, isLivePhoto: Bool, isHEIC: Bool }
""" + policy + """
enum CleanupToolStub { case photoCompression; var icon: Int { 0 }; var color: Int { 0 } }
func EmptyStateView(icon: Int, title: String, message: String, iconColor: Int,
                    actionTitle: String? = nil, action: () -> Void = {}) -> String { message }
func Text(_ value: String) -> String { value }
final class PhotoModel {
    var isLoading = false, showAllPhotos = false, filterHidesPhotos = false
    var photos: [AssetSummary] = []
}
func result(_ viewModel: PhotoModel) -> String {
    let isLoading = viewModel.isLoading, isEmpty = viewModel.photos.isEmpty, filterHidesPhotos = viewModel.filterHidesPhotos
    _ = (isLoading, isEmpty, filterHidesPhotos) // Archived views read these values from the model.
    let loadingView = "loading"
    var contentView: String {
""" + text + "\n    }\n    return " + results.replace("CleanupTool.photoCompression", "CleanupToolStub.photoCompression") + """
}
func testPhotoThresholdAgreesWithEmptyExplanationAndFilteredCount() -> (Int, Int) {
    let bytes = PhotoCompressionPolicy.minimumBytes, mb = bytes / 1_000_000
    precondition(bytes == (overrideMB ?? mb) * 1_000_000)
    var badEmpty = 0, badCount = 0
    let sizes = [bytes - 1, bytes, bytes + 1]
    for size in sizes { for count in 1...4 { for live in [false, true] { for heic in [false, true] {
        let assets = (0..<count).map { AssetSummary(id: String($0), fileSize: size, isLivePhoto: live, isHEIC: heic) }
        for excluded: Set<String> in [[], ["0"]] { for all in [false, true] {
            let model = PhotoModel()
            model.showAllPhotos = all
            model.photos = PhotoCompressionPolicy.candidates(from: assets, excluding: excluded, showAll: all)
            let eligible = live ? 0 : count - excluded.count
            let expected = all || (!heic && size >= bytes) ? eligible : 0
            precondition(model.photos.count == expected)
            model.filterHidesPhotos = !all && expected < eligible
            let actual = result(model)
            if expected > 0 {
                let suffix = all ? " photos" : " photos over " + String(mb) + " MB that can shrink"
                if actual != String(expected) + suffix { badCount += 1 }
            } else if model.filterHidesPhotos {
                if actual != "No photos over " + String(mb) + " MB are left to compress. HEIC photos are already small." {
                    badEmpty += 1
                }
            } else {
                precondition(actual == "You don't have any photos to compress.")
            }
        } }
    } } } }
    return (badEmpty, badCount)
}
"""


def run(version, sources):
    home, policy, view = sources
    strings = json.loads((ROOT / "ios/Tidybyte/Resources/Localizable.xcstrings").read_text())["strings"]
    translations = ROOT / "ios/scripts/localization/translations"
    languages = ["en"] + sorted(path.stem for path in translations.glob("[a-z]*.json"))
    markers = [strings["Start here. "]["localizations"][language]["stringUnit"]["value"] for language in languages]
    assert all(marker.strip() for marker in markers)
    if version != "current":  # PR #3 predates the translated marker.
        markers = ["Start here. "]
    code = "import Foundation\n" + test_selected_cleanup_card_announces_its_visible_recommendation(home)
    code += test_photo_threshold_agrees_with_empty_explanation_and_filtered_count(policy, view)
    code += """
let markers = try JSONDecoder().decode([String].self, from: Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1])))
let (empty, count) = testPhotoThresholdAgreesWithEmptyExplanationAndFilteredCount()
print(testSelectedCleanupCardAnnouncesItsVisibleRecommendation(markers), empty, count)
"""
    with tempfile.TemporaryDirectory() as temp:
        swift, binary, data = (Path(temp, leaf) for leaf in ("main.swift", "check", "markers.json"))
        swift.write_text(code)
        data.write_text(json.dumps(markers))
        subprocess.run([os.environ.get("SWIFTC", "swiftc"), str(swift), "-o", str(binary)], check=True)
        for mb in (None, 1, 2, 3, 7, 32):
            args = [binary, data] + ([str(mb)] if mb else [])
            output = subprocess.check_output(args, text=True)
            cards, empty, count = map(int, output.split())
            if version == "before":
                expected_copy_misses = (0, 0) if mb in (None, 2) else (28, 14)
                assert cards == 56 and (empty, count) == expected_copy_misses, output
            else:
                assert (cards, empty, count) == (0, 0, 0), (version, mb, output)
            print(version, mb or "shipped", "MB: card/empty/count mismatches", cards, empty, count)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", metavar="GIT_DIR")
    archive = parser.parse_args().archive
    if archive:
        for version, blobs in BLOBS.items():
            run(version, [subprocess.check_output(["git", "--git-dir", archive, "cat-file", "blob", sha], text=True)
                          for sha in blobs])
    run("current", [(CLEANUP / path).read_text() for path in FILES])
