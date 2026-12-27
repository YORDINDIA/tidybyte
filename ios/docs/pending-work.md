# Pending work: large-library resilience

What is still open after the large-library resilience work (resilient scans,
live results, windowed Scan More, Compression list fixes, tolerant resume).
Update this file in the same change that closes or opens an item.

PR #69 passed the [iPhone simulator CI suite](https://github.com/YORDINDIA/tidybyte/actions/runs/48222250374/job/148025131064)
(1,089 unit tests passed; 23 UI tests passed and 2 skipped). That run predates
the follow-up fixes and did not profile a 25,000+ item library on a device.

## 1. Verify before relying on any of it

| # | Item | How |
|---|---|---|
| V1 | Build the app and run the whole `Tidybyte` test scheme | `xcodegen generate`, then `xcodebuild ... test` (see `ios/AGENTS.md`). Run the suite on the exact revision being evaluated; the PR #69 run does not cover its follow-up fixes. |
| V2 | Measure on a 25,000+ item library | `npm run perf:seed 27000`; record `Summary build` numbers per `large-library-performance.md`. |
| V3 | Footer timing | Scan More should start only when the grid end scrolls into view (`LazyVStack` + `onAppear`), scroll position should hold across windows, and a short or empty result list should behave (see O4). |
| V4 | Compression lists | Progress ticks should redraw only the visible rows; check Photo and Video Compression with thousands of rows. |
| V5 | Swipe home | `SwipeHistoryReader` builds its own `ModelContext` in a detached task; confirm `ModelContainer` is `Sendable` and the counts match. |
| V6 | Crash diagnostics | On a real device: crash a build, open it again, and symbolicate the feedback email with `npm run symbolicate` ([crash-reports.md](crash-reports.md), section 5). The MetricKit JSON keys and the frame order come from documentation and one published payload, and `atos`, `dwarfdump` and `mdfind` were only tested with fakes. |
| V7 | Test expectations written by hand | `PhotoDeletionRetryTests` call and delete counts, `LocalizedValueCacheTests` French and German strings, the `isHEIC` table against Foundation, `BestAssetSelector` tie-breaks in Duplicates restore tests. |

## 2. Needs a native speaker

New strings with self-written translations in all 20 languages
(`ar bn de es fr gu he hi it ja kn ko ml mr pa pt-BR ru ta te zh-Hans`):

- "Photos scanned: %lld of %lld"
- "Scan More"
- "None found in the photos scanned so far."
- "Nothing Yet"
- "Select and delete once the scan finishes."

## 3. Open decisions

| # | Decision | Current behaviour |
|---|---|---|
| D1 | Low Power Mode and launch scans | Does not defer the daily widget scan (warm pass is about 1 s). One line in `BackgroundScanGate.shouldDefer`. |
| D2 | Crash reports in the feedback email | Up to three local MetricKit reports, crashes first, are in the diagnostics block that the user reviews in the mail composer: binary names and UUIDs, offsets, codes, termination reason, and the name, class and format string of an Objective-C exception, never its composed message or arguments. The privacy page does not mention them. Decide whether to add a sentence to its sections 2 and 5 (20 translations). To remove them, revert one hunk in `HappyPathPromptCard.swift`. |
| D3 | Collapsed exact group in Duplicates "all" view | The survivor appears in neither list. Pinned by `testACollapsedExactGroupsSurvivorStaysOutOfBothLists`. |
| D4 | Text Photos on limited access | A relaunch auto-resumes the next window; Blurry and Smart Categories go idle. Not unified. |
| D5 | Failed batch deletes | At most six retries splitting the batch in halves. One undeletable photo in a 5,000 batch leaves about 625 reported failed and needs a retry. Raise `PhotoLibraryService.maxRetryChanges` for finer isolation. |
| D6 | Blurry, Text Photos, Smart Categories window overshoot | A window resumed after a system kill can analyze up to 1,000 more than its budget. Fixing it needs the window start in the checkpoint. Pinned by a test. |

## 4. Known open issues

| # | Issue | Notes |
|---|---|---|
| O1 | Verify edit-safe Similar restore on an iCloud library | New saved groups check per-asset modification dates before restoring results or picks. Legacy groups still use the scan completion date. |
| O2 | Measure checkpoint writes across repeated library changes | Duplicates can now save its versioned work across epoch changes within the same run and access scope. Writes are still throttled; measure bytes and latency on a large iCloud library. |
| O3 | Cold-cache first launch reads the whole library once (1 to 2 minutes) | By design of `ResourceCache`; see "Known remaining costs" in `large-library-performance.md`. |
| O4 | Footer in a short grid starts the next window at once | Intended ("fill the view"), but unobserved on a device. |
| O5 | A daily scan already running is not interrupted by a user scan | `BackgroundScanGate` only holds back starts. A scan started with no visible tool is not counted as a user scan (`ScanSessionCoordinator.didStart`). |
| O6 | Duplicates "all" mode and `delete(group:)` paths | Covered by the PR #69 simulator suite; repeat on the revision being evaluated. |
| O7 | `applyFilter` in Photo Compression builds all items in one synchronous pass | About 50 to 100 ms at 25,000 (estimate); async would change test-visible semantics. |
| O8 | Head-of-line blocking on the `SavedScanStore` serial queue | A read waits behind queued checkpoint writes. A concurrent read queue would break the read-after-remove ordering, so it is left alone. |
| O9 | `selection(name:)` and `restoreFirstSelection` build sets and arrays on the main actor | A few milliseconds at 25,000 ids (estimate). |
| O10 | Scan-start planning runs on the main actor | `ScanResume.processedIds`, `BlurryScanPlan.make` (sorts the library), `ScanWindow.cutIndex`: a few ms each (estimate). |
| O11 | Each window re-fetches candidate summaries | Relies on `ResourceCache`; Text Photos and Smart Categories. |
| O12 | Downgrade caveat | An older build reading a new Duplicates checkpoint may fail to decode (the `assetIds` key was dropped). Unverified. |
| O15 | Selection save ordering | `saveSelection` coalescing skips an earlier queued save when a newer one is queued before it runs, so a load queued between the two reads the older file. No caller does this today. |

## 5. Not started

- Similar and Duplicates are not windowed: they compare photos with each other,
  so a window would lose matches across windows.
