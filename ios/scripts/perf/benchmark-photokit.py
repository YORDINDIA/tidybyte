"""Run the Release Storage benchmark on one disposable iPhone simulator (from ios/)."""
import base64
import json
import os
from pathlib import Path
import plistlib
import subprocess
import tempfile
import time

APP = "com.sakshammittal.tidybyte"
COUNT = 27_000


def run(*args, capture=False, timeout=1800):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE if capture else None,
                          timeout=timeout).stdout


def sim(*args, **kwargs):
    return run("xcrun", "simctl", *args, **kwargs)


def measure(udid, pid, label, out, expected=None):
    # The disposable simulator has no previous benchmark. PID identifies the launch;
    # the changed-library phase also requires a count impossible before the import.
    deadline = time.monotonic() + 600
    container = Path(sim("get_app_container", udid, APP, "data", capture=True).strip())
    stable_since, largest = 0, -1
    while time.monotonic() < deadline:
        samples = sorted((container / "tmp").glob(f"summary-{pid}-*.tsv"),
                         key=lambda p: int(p.stem.rsplit("-", 1)[-1]))
        rows = [tuple(map(int, sample.read_text().split())) for sample in samples]
        if rows:
            (out / f"{label}.tsv").write_text("".join(
                "\t".join(map(str, row)) + "\n" for row in rows))
        index = None
        if expected is not None:
            index = next((i for i, row in enumerate(rows) if row[0] == expected), None)
        elif rows:
            # On a fresh runtime, wait for startup passes to settle before counting its stock media.
            maximum = max(row[0] for row in rows)
            if maximum != largest:
                largest, stable_since = maximum, time.monotonic()
            if time.monotonic() - stable_since >= 8:
                index = next(i for i, row in enumerate(rows) if row[0] == largest)
        if index is not None:
            coverage = samples[index].with_suffix(".json").read_bytes()
            (out / f"{label}-fetch.json").write_bytes(coverage)
            return rows[index], json.loads(coverage)
        time.sleep(3)
    sim("io", udid, "screenshot", str(out / f"{label}.png"))
    raise RuntimeError(f"No fresh {label} summary for PID {pid}, expected {expected} assets; see {out}")


def checkpoint_coverage(fetch, cache):
    expected = set(fetch["assets"])
    with cache.open("rb") as source:
        saved = [item["id"] for item in plistlib.load(source)["items"]]
    actual = set(saved)
    missing = expected - actual
    invalidated = set(fetch["invalidatedDuringFetch"])
    memory_missing = set(fetch["missingInMemory"])
    return {
        "saved": len(actual),
        "missingOnDisk": sorted(missing),
        "unexpectedOnDisk": sorted(actual - expected),
        "duplicateDiskIDs": len(saved) - len(actual),
        "missingWithoutObservedInvalidation": sorted((missing | memory_missing) - invalidated),
    }


READ_CAUSES = ("cacheMiss", "versionChanged", "staleRefresh")


def import_read_breakdown(fetch, previous_ids, total_reads):
    """Compare actual read events with membership from the warm launch."""
    counts = {}
    for cause in READ_CAUSES:
        ids = fetch[cause]
        counts[cause] = {
            "new": sum(asset not in previous_ids for asset in ids),
            "existing": sum(asset in previous_ids for asset in ids),
        }
    if sum(sum(bucket.values()) for bucket in counts.values()) != total_reads:
        raise ValueError("PhotoKit read attribution does not match the measured read total")
    return counts


def main():
    out = Path(os.environ.get("RUNNER_TEMP", tempfile.gettempdir())) / "photokit-27000"
    out.mkdir(exist_ok=True)
    summary = Path(os.environ.get("GITHUB_STEP_SUMMARY", out / "summary.md"))

    def report(text):
        print(text, flush=True)
        with summary.open("a") as dest:
            print(text, file=dest)

    def record(label, pid, row):
        report(f"| {label} | {pid} | {row[0]} | {row[1]} | {row[2]} |")

    devices = json.loads(sim("list", "devices", "available", "-j", capture=True))["devices"]
    runtimes = sorted((r for r in devices if ".iOS-" in r),
                      key=lambda r: tuple(map(int, r.rsplit("iOS-", 1)[1].split("-"))), reverse=True)
    runtime, phone = next((r, d) for r in runtimes for d in devices[r]
                          if d["name"].startswith("iPhone") and "Duo" not in d["name"])
    udid = sim("create", "TidyByte PhotoKit benchmark", phone["deviceTypeIdentifier"], runtime, capture=True).strip()
    try:
        sim("boot", udid)
        run("xcodegen", "generate")
        build = out.parent / f"photokit-build-{udid}"
        # TCC can leave the read/write status undetermined after a successful
        # simctl grant. Use the same permission flow as the iPhone UI suite.
        # Parallel XCTest would set permission on a cloned device.
        run("xcodebuild", "test", "-project", "Tidybyte.xcodeproj", "-scheme", "Tidybyte",
            "-configuration", "Release", "-destination", f"platform=iOS Simulator,id={udid}",
            "-derivedDataPath", str(build), "-parallel-testing-enabled", "NO",
            "-only-testing:TidybyteUITests/DuoLayoutUITests/testGrantFullPhotosAccessForStorageBenchmark",
            "SWIFT_ACTIVE_COMPILATION_CONDITIONS=$(inherited) TIDYBYTE_STORAGE_BENCHMARK",
            "ENABLE_TESTABILITY=YES", "CODE_SIGNING_ALLOWED=NO")

        def launch():
            line = sim("launch", "--terminate-running-process", udid, APP, "-hasCompletedOnboarding", "YES", capture=True)
            pid = int(line.strip().rsplit(":", 1)[1])
            return pid

        report(f"### PhotoKit Release benchmark\n\n{phone['name']} · {runtime.rsplit('.', 1)[-1]} · `{udid}`\n")
        report("| Phase | Launch PID | Assets | Resource reads | Summary build (ms) |\n|---|---:|---:|---:|---:|")
        pid = launch()
        stock, _ = measure(udid, pid, "stock", out)
        record("Stock library", pid, stock)
        sim("terminate", udid, APP)
        # Keep the real Photos grant. Only clear this benchmark app's cache
        # while it is stopped, so the seeded launch starts with no saved reads.
        container = Path(sim("get_app_container", udid, APP, "data", capture=True).strip())
        cache = container / "Library/Caches/ResourceCache.plist"
        cache.unlink(missing_ok=True)
        run("npm", "run", "perf:seed", "--", "--count", str(COUNT), "--udid", udid, timeout=2700)

        cold_pid = launch()
        count = stock[0] + COUNT
        cold, fetch = measure(udid, cold_pid, "cold", out, count)
        record("First launch after seed", cold_pid, cold)
        expected_ids = set(fetch["assets"])
        errors = []
        if len(expected_ids) != count or cold[1] != count:
            errors.append(f"Cold pass expected {count} distinct assets and reads, saw {len(expected_ids)} and {cold[1]}")

        # Read the exact checkpoint the next process will inherit, while the
        # app is stopped. Preserve the first cold result even if Photos changed
        # some assets during its several-minute enumeration.
        pid = cold_pid
        for phase in ("cold", "settling"):
            sim("terminate", udid, APP)
            coverage = checkpoint_coverage(fetch, cache)
            (out / f"{phase}-checkpoint.json").write_text(json.dumps(coverage))
            missing = len(coverage["missingOnDisk"])
            unmatched = len(coverage["missingWithoutObservedInvalidation"])
            report(f"{phase} checkpoint: {coverage['saved']}/{count} IDs saved, {missing} missing; "
                   f"{len(fetch['missingInMemory'])} missing in memory, {len(fetch['invalidatedDuringFetch'])} "
                   f"invalidated during the fetch, {unmatched} missing without an observed invalidation.")
            if unmatched or coverage["unexpectedOnDisk"] or coverage["duplicateDiskIDs"]:
                errors.append(f"{phase} checkpoint has unexplained or invalid IDs; see its checkpoint artifact")
            if not missing:
                break
            if phase == "settling":
                errors.append(f"The checkpoint is still missing {missing} IDs after its settling launch")
                break
            pid = launch()
            settling, fetch = measure(udid, pid, "settling", out, count)
            record("First relaunch from incomplete checkpoint", pid, settling)
            if set(fetch["assets"]) != expected_ids:
                errors.append("Seeded library membership changed during the settling launch")

        warm_pid = launch()
        if warm_pid == pid:
            raise RuntimeError("The warm measurement requires a fresh process")
        warm, warm_fetch = measure(udid, warm_pid, "relaunch", out, count)
        record("Measured relaunch", warm_pid, warm)
        if set(warm_fetch["assets"]) != expected_ids or warm[1] != 0:
            errors.append(f"Warm relaunch expected the same {count} assets and zero reads, saw {warm[1]} reads")

        # The seeder writes only 16x16 files. This is a separate, valid 1x1 PNG.
        extra = out / "one-new-photo.png"
        extra.write_bytes(base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNQjeYGAAE0AIzysomKAAAAAElFTkSuQmCC"))
        sim("addmedia", udid, str(extra))
        changed, changed_fetch = measure(udid, warm_pid, "library-change", out, count + 1)
        record("One import with Storage open", warm_pid, changed)
        breakdown = import_read_breakdown(changed_fetch, set(warm_fetch["assets"]), changed[1])
        report(f"Import read causes (new versus existing assets): `{json.dumps(breakdown, sort_keys=True)}`")
        changed_ids = set(changed_fetch["assets"])
        if not expected_ids < changed_ids or len(changed_ids) != count + 1 or changed[1] > 1:
            errors.append(f"Import expected the original library plus one asset and at most one read; saw {changed[1]} reads")
        if errors:
            raise RuntimeError("\n".join(errors))
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", udid], check=False, timeout=90)
        sim("delete", udid)


if __name__ == "__main__":
    main()
