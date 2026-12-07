"""Run the Release Storage benchmark on one disposable iPhone simulator (from ios/)."""
import base64
import json
import os
from pathlib import Path
import plistlib
import re
import subprocess
import tempfile
import time

APP = "com.sakshammittal.tidybyte"
COUNT = 27_000
SUMMARY = re.compile(r"Summary build: (\d+) assets, (\d+) resource reads, (\d+) ms")
PREDICATE = f'subsystem == "{APP}" AND category == "PhotoLibrary" AND (eventMessage BEGINSWITH "Summary build:" OR eventMessage BEGINSWITH "Library change:")'


def run(*args, capture=False, timeout=1800):
    return subprocess.run(args, check=True, text=True, stdout=subprocess.PIPE if capture else None,
                          timeout=timeout).stdout


def sim(*args, **kwargs):
    return run("xcrun", "simctl", *args, **kwargs)


def measure(udid, pid, label, out, expected=None):
    # The disposable simulator has no previous benchmark. PID identifies the launch;
    # the changed-library phase also requires a count impossible before the import.
    deadline = time.monotonic() + 600
    stable_since, largest = 0, -1
    while time.monotonic() < deadline:
        raw = sim("spawn", udid, "log", "show", "--info", "--style", "ndjson",
                  "--last", "20m", "--predicate", PREDICATE, capture=True, timeout=90)
        (out / f"{label}.ndjson").write_text(raw)
        rows = []
        for line in raw.splitlines():
            if not line.startswith("{"):
                continue
            event = json.loads(line)
            match = SUMMARY.fullmatch(event.get("eventMessage", ""))
            if event.get("processID") == pid and match:
                rows.append(tuple(map(int, match.groups())))
        if expected is not None:
            for row in rows:
                if row[0] == expected:
                    return row
        elif rows:
            # On a fresh runtime, wait for startup passes to settle before counting its stock media.
            maximum = max(row[0] for row in rows)
            if maximum != largest:
                largest, stable_since = maximum, time.monotonic()
            if time.monotonic() - stable_since >= 8:
                return next(row for row in rows if row[0] == largest)
        time.sleep(3)
    raise RuntimeError(f"No fresh {label} summary for PID {pid}, expected {expected} assets; see {out}")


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
        run("xcodebuild", "-project", "Tidybyte.xcodeproj", "-scheme", "Tidybyte", "-configuration", "Release",
            "-destination", f"platform=iOS Simulator,id={udid}", "-derivedDataPath", str(build),
            "CODE_SIGNING_ALLOWED=NO", "build")
        app = build / "Build/Products/Release-iphonesimulator/Tidybyte.app"
        sim("bootstatus", udid, "-b")
        sim("spawn", udid, "log", "config", "--subsystem", APP, "--mode", "level:info,persist:info")

        def install():
            sim("install", udid, str(app))
            sim("privacy", udid, "grant", "photos", APP)

        def launch():
            line = sim("launch", udid, APP, "-hasCompletedOnboarding", "YES", capture=True)
            pid = int(line.strip().rsplit(":", 1)[1])
            sim("openurl", udid, "tidybyte://storage")
            return pid

        report(f"### PhotoKit Release benchmark\n\n{phone['name']} · {runtime.rsplit('.', 1)[-1]} · `{udid}`\n")
        report("| Phase | Launch PID | Assets | Resource reads | Summary build (ms) |\n|---|---:|---:|---:|---:|")
        install()
        pid = launch()
        stock = measure(udid, pid, "stock", out)
        record("Stock library", pid, stock)
        sim("terminate", udid, APP)
        sim("uninstall", udid, APP)
        run("npm", "run", "perf:seed", "--", "--count", str(COUNT), "--udid", udid, timeout=2700)

        install()
        cold_pid = launch()
        count = stock[0] + COUNT
        cold = measure(udid, cold_pid, "cold", out, count)
        record("First launch after seed", cold_pid, cold)
        container = Path(sim("get_app_container", udid, APP, "data", capture=True).strip())
        with (container / "Library/Caches/ResourceCache.plist").open("rb") as f:
            cached_count = len(plistlib.load(f)["items"])
        if cached_count != count:
            raise RuntimeError(f"Only {cached_count} of {count} assets reached the persisted cache")

        sim("terminate", udid, APP)
        warm_pid = launch()
        if warm_pid == cold_pid:
            raise RuntimeError("The warm measurement requires a fresh process")
        warm = measure(udid, warm_pid, "relaunch", out, count)
        record("Relaunch with persisted cache", warm_pid, warm)

        # The seeder writes only 16x16 files. This is a separate, valid 1x1 PNG.
        extra = out / "one-new-photo.png"
        extra.write_bytes(base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGNQjeYGAAE0AIzysomKAAAAAElFTkSuQmCC"))
        sim("addmedia", udid, str(extra))
        changed = measure(udid, warm_pid, "library-change", out, count + 1)
        record("One import with Storage open", warm_pid, changed)
        if warm[1] != 0 or changed[1] > 1:
            raise RuntimeError(f"Expected zero fresh-cache reads on relaunch and at most one for the import; saw {warm[1]} and {changed[1]}")
    finally:
        subprocess.run(["xcrun", "simctl", "shutdown", udid], check=False, timeout=90)
        sim("delete", udid)


if __name__ == "__main__":
    main()
