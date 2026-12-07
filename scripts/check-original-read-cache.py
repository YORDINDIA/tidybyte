"""Exercise the iOS cache policy with a Swift recorder in place of PhotoKit.

Run from any directory. --app selects a historical Tidybyte source directory.
--network-hash selects the earlier contract, when hashing could download data.
The request's network setting, code after its continuation completes and the
memory-warning task body come from the selected checkout. The recorder supplies
the completion value and cached IDs. No photo or notification APIs are called.
"""

import argparse
import os
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def original_read(source, signature, result, type_name):
    method = source.split("    func " + signature, 1)[1].split("\n    }", 1)[0]
    request, finish = method.rsplit("\n        }", 1)
    network, = [line.strip() for line in request.splitlines() if line.strip().startswith("options.isNetworkAccessAllowed =")]
    return f"""
    func {result}Read(asset: Asset, {result}: {type_name}?) -> {type_name}? {{
        {network}
        {finish}
    }}
    """


def warning_task(source):
    observer = source.split("forName: UIApplication.didReceiveMemoryWarningNotification,", 1)[1]
    # Both archived and current callbacks perform their eviction in a Task.
    task = observer.split("Task {", 1)[1].split("}", 1)[0]
    return "func warn() async { " + task + "\n}"


RECORDER = """
import Foundation

struct Asset { let localIdentifier: String }
struct Options { var isNetworkAccessAllowed = false }
final class PhotoService {
    var options = Options()
    var cached = Set<String>()
    func forgetResources(of id: String) { cached.remove(id) }
    func discardCachedResources() async { cached.removeAll() }
}
final class ImageCache {
    static let shared = ImageCache()
    var cached = Set<String>()
    func removeAll() async { cached.removeAll() }
}
"""


def test_original_read_outcomes(services, network_hash):
    service = (services / "PhotoLibraryService.swift").read_text()
    return (
        "extension PhotoService {\n"
        + original_read(service, "sha256ForPrimaryResource(of asset: PHAsset)", "hash", "String")
        + original_read(service, "loadFullImageData(for asset: PHAsset)", "data", "Data")
        + "}\n"
        + f"let expectedHashNetwork = {str(network_hash).lower()}\n"
        + """
let service = PhotoService()
let asset = Asset(localIdentifier: "read asset")
for mask in 0..<8 {
    let warm = subset(mask).union([asset.localIdentifier])
    for success in [false, true] {
        service.cached = warm
        let digest = success ? "hash" : nil
        check(service.hashRead(asset: asset, hash: digest) == digest)
        check(service.options.isNetworkAccessAllowed == expectedHashNetwork)
        check(service.cached == (expectedHashNetwork ? warm.subtracting([asset.localIdentifier]) : warm))
        service.cached = warm
        let bytes = success ? Data([1, 2, 3]) : nil
        check(service.dataRead(asset: asset, data: bytes) == bytes)
        check(service.options.isNetworkAccessAllowed)
        check(service.cached == warm.subtracting([asset.localIdentifier]))
    }
}
"""
    )


def test_memory_warning_evictions(services):
    monitor = (services / "LibraryChangeMonitor.swift").read_text()
    return (
        "let photoService = PhotoService()\n"
        + warning_task(monitor)
        + """
for images in 0..<8 {
    for resources in 0..<8 {
        ImageCache.shared.cached = subset(images)
        photoService.cached = subset(resources)
        await warn()
        check(ImageCache.shared.cached.isEmpty)
        check(photoService.cached == subset(resources))
    }
}
"""
    )


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--app", type=Path, default=ROOT / "ios/Tidybyte")
    args.add_argument("--network-hash", action="store_true")
    options = args.parse_args()
    services = options.app / "Services"
    code = RECORDER + """
var failed = 0
var checks = 0
func check(_ condition: Bool) {
    checks += 1
    if !condition { failed += 1 }
}
func subset(_ mask: Int) -> Set<String> {
    Set(["a", "b", "c"].enumerated().compactMap { mask & (1 << $0.offset) == 0 ? nil : $0.element })
}
"""
    code += test_original_read_outcomes(services, options.network_hash)
    code += 'print("Original read policy:", failed, "failures in", checks, "checks")\nlet readFailures = failed, readChecks = checks\n'
    code += test_memory_warning_evictions(services)
    code += 'print("Memory warning:", failed - readFailures, "failures in", checks - readChecks, "checks")\nexit(failed == 0 ? 0 : 1)\n'
    with tempfile.TemporaryDirectory() as folder:
        swift = Path(folder) / "main.swift"
        swift.write_text(code)
        return subprocess.run([os.environ.get("SWIFT_EXEC", "swift"), str(swift)]).returncode


if __name__ == "__main__":
    raise SystemExit(main())
