"""Check every modeled obligation and retained counterexample with the z3 CLI."""
from itertools import zip_longest
from pathlib import Path
import subprocess
import sys
import time


ROOT = Path(__file__).resolve().parents[1]
# In query order: negated invariants have no model; historical bugs and
# stronger claims outside a model's assumptions have concrete witnesses.
EXPECTED = {
    "ios/scripts/perf/batch-progress.smt2": "unsat unsat unsat sat sat",
    "ios/scripts/perf/compression-ownership.smt2": "unsat unsat unsat sat unsat unsat sat unsat sat",
    "ios/scripts/perf/deletion-retry.smt2": "unsat unsat unsat unsat unsat unsat sat",
    "ios/scripts/perf/oauth-grant.smt2": "unsat unsat unsat unsat unsat unsat sat sat sat sat",
    "ios/scripts/perf/resource-clear.smt2": "unsat unsat unsat sat sat",
    "ios/scripts/perf/resource-file.smt2": "unsat unsat unsat unsat unsat sat sat",
    "ios/scripts/perf/scan-counts.smt2": "unsat unsat unsat unsat sat unsat",
    "ios/scripts/perf/scan-progress.smt2": "unsat unsat unsat sat sat",
    "ios/scripts/perf/swipe-decision.smt2": "unsat unsat unsat sat",
    "ios/scripts/perf/thumbnail-stamp.smt2": "unsat unsat unsat sat",
    "ios/scripts/perf/visual-index.smt2": "unsat unsat unsat",
    "macos/Tests/Proofs/folder-bookmark-restore.smt2": "unsat unsat sat",
    "macos/Tests/Proofs/path-prefix.smt2": "unsat unsat unsat unsat",
}


def check():
    models = {str(path.relative_to(ROOT)) for folder in ("ios/scripts/perf", "macos/Tests/Proofs")
              for path in (ROOT / folder).glob("*.smt2")}
    if models != EXPECTED.keys():
        raise ValueError(f"Missing models: {sorted(EXPECTED.keys() - models)}; "
                         f"models without expectations: {sorted(models - EXPECTED.keys())}")

    passed = []
    durations = []
    for path, expected in EXPECTED.items():
        started = time.monotonic()
        result = subprocess.run(["z3", "-smt2", ROOT / path], capture_output=True, text=True, timeout=60)
        durations.append((path, time.monotonic() - started))
        lines = result.stdout.splitlines()
        diagnostics = [line for line in lines if line.startswith("(error") or line == "unsupported"]
        if result.returncode or result.stderr or diagnostics:
            raise ValueError(f"{path}: Z3 exited {result.returncode}\n" +
                             (result.stderr + "\n".join(diagnostics) or result.stdout).strip())
        # get-value may print multi-line expressions for the satisfiable cases.
        answers = [line for line in lines if line in {"unsat", "sat", "unknown"}]
        for index, (want, got) in enumerate(zip_longest(expected.split(), answers), 1):
            if got != want:
                raise ValueError(f"{path}, query {index}: expected {want or 'no further result'}, got {got or 'no result'}")
        passed.extend(answers)
    unsat = passed.count("unsat")
    sat = passed.count("sat")
    if (unsat, sat) != (52, 20):
        raise ValueError(f"unexpected proof inventory: {unsat} UNSAT obligations, {sat} SAT witnesses")
    slowest = ", ".join(f"{path} {duration:.3f}s" for path, duration in sorted(durations, key=lambda item: item[1], reverse=True)[:3])
    print(f"{len(models)} models: {unsat} UNSAT obligations, {sat} SAT witnesses")
    print(f"slowest models: {slowest}")


if __name__ == "__main__":
    try:
        check()
    except (OSError, ValueError, subprocess.TimeoutExpired) as error:
        sys.exit(str(error))
