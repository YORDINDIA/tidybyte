# Cross-product hardening report

Date: 2026-12-12

## Completed changes

- Rebuilt the website output from the current release data. The website gate now passes all 62 tests, asset checks, SEO checks, route checks, and OG-card checks.
- Replaced the non-terminating recursive path-prefix SMT encoding with a bounded symbolic byte model. The checker still reports 52 UNSAT obligations and 20 SAT witnesses.
- Added explicit proof inventory counts and slowest-model timings to `scripts/check-smt.py`.
- Hardened the iOS language-picker UI test for lazy rows on iOS 27. The affected test now passes.
- Removed an unused helper from the path-prefix proof model.

## Verification results

| Product | Result |
|---|---|
| iOS unit tests | 1,107 passed, 0 failed |
| iOS affected UI test | 1 passed, 0 failed |
| macOS Swift tests | 859 passed, 2 existing skips, 0 failed |
| macOS SwiftLint | 0 violations in 289 files |
| macOS MCP end to end | All checks passed |
| Android standard and Google gate | Passed all gate stages |
| Website checks | 62 passed, 0 failed |
| Formal proofs | 52 UNSAT obligations, 20 SAT witnesses |

## Performance measurements

- macOS planner kernel: 617.575 ms baseline, 15.8872 ms current, 38.87×.
- macOS folder query: 10.4282 ms baseline, 0.0046667 ms current, 2,234.59×.
- Existing iOS review-kernel target remains 973× from the repository verification baseline. A full rerun requires the dedicated iOS performance harness and is not part of the simulator test gate.
- Android album loading now reuses the folder snapshot until the library epoch changes. A 100-open regression workload performs one MediaStore scan instead of 100, while queued moves are still read on every call. The test also verifies one fresh query after an epoch change.

## Remaining limits

- The full iOS UI suite was interrupted after the unit suite and the affected language tests. The interruption happened during the long review-accessibility run. The affected failure was fixed and rerun successfully.
- Android emulator QA was not run because this machine has no approved `tb30`, `tb34`, `tb36`, or `tb36aosp` AVD listed by the gate environment. JVM and static gates passed.
- Physical Photos-library behavior, iCloud timing, real permission transitions, and signed release validation still require device or release credentials.
- The current tree already reduced total tracked text from 770,422 to 448,223 lines against the documented audit baseline. Authored product lines increased from 117,193 to 120,209, so no arbitrary authored-code deletion was made.
