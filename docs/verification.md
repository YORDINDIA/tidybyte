# Performance and verification

The baseline for all comparisons is `80c9db9582027c9842c0a65bb4597dc54c59e225`.

## Timings

| Workload | Before | After | Speedup |
|---|---:|---:|---:|
| iOS swipe review, keep 13,500 of 27,000 marked photos | 17,526.8 ms | 18.0 ms | 973× |
| iOS visual duplicate candidate generation, 27,000 dispersed hashes | 888.1 ms | 320.8 ms | 2.77× |
| iOS visual duplicate candidate generation, 27,000 clustered hashes | 18,339.0 ms | 1,865.4 ms | 9.83× |
| Mobile homepage, cold largest contentful paint | 900 ms | 612 ms | 1.47× |
| Mobile homepage, browser layout CPU time | 536.5 ms | 184.6 ms | 2.91× |

The iOS figures are medians of five alternating optimized Swift runs on Linux. The harness compiles the production methods for each revision and compares results. Review includes list, size and undo updates. Asset fetching, Vision, disk, rendering and simulator startup fall outside these timings. Earlier five-pair runs of the same kernel measured 692× (17,626.5 ms versus 25.5 ms), 912× and 985×. The table uses the five-pair run for PR #65. A separate differential check compared 8,192 resulting states, including repeated reviews, absent size records and unrelated undo entries. After the follow-up protected saved decisions during a stale review, the same state comparison passed and a new five-pair run measured 18,074.9 ms versus 25.0 ms (722×). A local compiler check overlapped the start of that run.

The website figures are medians of nine paired cold Chromium loads per version with a 390 × 844 viewport, 2× device pixel density, 4× CPU slowdown, 40 ms latency, 4 Mbps bandwidth, Brotli and the default motion preference. With reduced motion, cold LCP fell from 996 ms to 672 ms. The new build had the lower LCP in seven of nine default-motion pairs and eight of nine reduced-motion pairs. On the homepage cleanup demo, 16 clicks triggered 32 synchronous layouts before and 16 after. Website latency varies with network, device and content. A 100× cold-load improvement on this profile would require LCP within 9 ms. The configured 40 ms request latency alone exceeds that budget on a fresh navigation.

A repeat against the final changes measured the 27,000-photo review kernel at 17,687.9 ms before and 21.2 ms after (833× across five alternating pairs). The benchmark returned 13,500 items for each build. In a separate run on the same cold Chromium profile, homepage LCP fell from 1,080 ms to 712 ms (1.52×), and layout CPU time fell from 558.3 ms to 234.1 ms (2.39×). The revised site painted earlier in all nine pairs. All 491 tracked baseline website files matched the baseline Git blobs used to build the archived site.

An additional nine-pair control under the same browser and network settings compared the revised homepage with a 403-byte HTML page containing only its LCP paragraph. The full page painted in 640 ms and the paragraph alone in 144 ms (medians in that run). That control measures protocol and browser costs for this device profile. The 9 ms target still falls below the configured request latency. Timings will vary on other devices and networks.

A separate interaction benchmark clicks the theme picker on the 2,058-element mobile homepage. At 4× CPU slowdown with reduced motion, switching palettes took 254.2 ms and choosing the active palette took 28.2 ms (medians of five trials). The measurement runs from trusted click to a task after the next animation frame. An experiment that restored keyboard focus earlier made the switch take longer, so the site keeps its original focus behavior.

Run these commands from the repository root with Git and Swift available.

```sh
python3 ios/scripts/perf/benchmark-core.py review
python3 ios/scripts/perf/benchmark-core.py hashes
python3 ios/scripts/perf/benchmark-core.py clustered
```

For the website, build separate checkouts of the baseline and the edited tree with `npm ci && npm run build` in each `website/` directory. Run the harnesses from the edited checkout against the two production output directories. The following commands assume the baseline build is at `/tmp/base/dist`.

```sh
cd website
node scripts/bench-home-load.mjs /tmp/base/dist dist
node scripts/benchmark-interactions.mjs /tmp/base/dist dist
node scripts/benchmark-theme.mjs dist
```

### Reading an article from the blog index

A reader tapped the visible “Are Photo Cleaner Apps Safe?” card on `/blog`, followed its contents link to the FAQ and expanded the first answer. Nine alternating pairs on the mobile profile above produced these medians. Each visit began in a fresh browser context and reused the assets fetched by the index during article navigation.

| Elapsed time from the tap | Baseline | Follow-up |
|---|---:|---:|
| Article card to the article’s largest contentful paint | 367.5 ms | 385.8 ms |
| Contents link to the end of the native scroll to the FAQ | 1,537.1 ms | 1,535.0 ms |
| First question to the next-frame task with its answer visible | 32.6 ms | 30.8 ms |

A 100× improvement on article navigation would require 3.7 ms on this workload. Neither build approached it. With the operating system’s reduced-motion preference enabled, five follow-up visits reached the FAQ in a median 8.5 ms. The default-motion interval includes the browser’s smooth scroll.

The harness checks both builds before timing them. Across all 45 article routes, the title, canonical URL and whitespace-normalized main text matched, as did 921 headings, 321 contents links, 205 FAQ question-and-answer groups, 180 images (source, description and dimensions), and 964 links. From the edited checkout’s `website/` directory, run against the two production builds described above. Set `PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH` when using a system Chromium installation.

```sh
node scripts/benchmark-article.mjs /tmp/base/dist dist
BENCH_REDUCED_MOTION=1 BENCH_PAIRS=5 node scripts/benchmark-article.mjs /tmp/base/dist dist
```

A follow-up benchmark restored 27,000 Smart Categories results to their listing order. Nine alternating optimized Swift pairs measured 151.6 ms for the original rank-and-sort method and 12.5 ms for the single snapshot pass. Inputs were unique `photo-N` identifiers fed in `(index × 1009) mod 27000` order, with the identity sequence as the required result. The benchmark excludes classification and Photos access. The generated tests separately check repeated IDs, missing snapshot IDs and precedence between saved and newly analyzed rows.

## Formal proofs and counterexamples

Run `python3 scripts/check-smt.py` from the repository root with `z3` on your path. CI uses Z3 4.13.3. The checker expects all 52 negated invariants to be unsatisfiable and all 20 historical or boundary counterexamples to remain satisfiable, in the order specified for each of the 13 models. The models state the assumptions under which the results hold.

## Persisted photo resources

An optimized Linux replay used the production Swift resource cache with a deterministic reader for 27,000 IDs. The initial fill made 27,000 reads. After saving and relaunching, all entries were cache hits. Evicting one ID, either directly or by trimming a full-library result, produced exactly one miss on reopening. All 26,999 unaffected IDs were hits. Saving that read and reopening again produced zero misses. These counts isolate cache behavior from PhotoKit and storage-device latency.

The Mac app workflow also accepts the `photokit_benchmark` dispatch input. It builds the iOS app in Release, seeds a fresh iPhone simulator with 27,000 photos, opens Storage, relaunches the app with its saved cache and adds one new photo. The benchmark build opens the Storage tab directly. After each full-library build finishes timing, it writes its count, resource reads and milliseconds to a process-specific simulator file. The workflow copies these samples into an artifact and summarizes each phase. Run `gh workflow run macos.yml --ref YOUR_BRANCH -f photokit_benchmark=true` from a checkout that contains the driver.

A Release iPhone simulator with six stock assets imported 27,000 additional photos. The first seeded pass enumerated all 27,006 assets and made 27,006 resource reads in 455,800 ms. Its saved file contained 26,929 entries, so this run ended before either relaunch or the one-photo change. A local replay produced the same deficit when 77 IDs were invalidated during a fetch. The original simulator trace has insufficient information to establish its cause. The driver now records missing IDs and observed invalidations, measures a partially cached relaunch separately, and requires zero reads after a complete checkpoint. [Simulator run and artifact](https://github.com/YORDINDIA/tidybyte/actions/runs/47832850112)

A second Release simulator run at `eba2df9` imported 27,000 photos and verified the complete 27,006-ID disk checkpoint. The table shows successive Storage summary builds from that run. [Workflow log](https://github.com/YORDINDIA/tidybyte/actions/runs/47844781664) · [Raw measurements and coverage](https://github.com/YORDINDIA/tidybyte/actions/runs/47844781664/artifacts/16074483565)

| Summary build | Assets | Resource reads | Time |
|---|---:|---:|---:|
| First build with an empty cache | 27,006 | 27,006 | 453,370 ms |
| Relaunch with the complete cache | 27,006 | 0 | 3,282 ms |
| First build containing the new photo | 27,007 | 4 | 2,914 ms |
| Next build with the same 27,007 photos | 27,007 | 0 | 1,718 ms |

The warm summary was 138.1× faster than the cold summary in the same build. These durations cover summary construction. The first import pass retained every previous ID and added exactly one. Its four reads disprove the proposed one-read limit on this simulator. At least three reads concerned retained assets. The trace records zero invalidations during that fetch and contains neither the read IDs nor events between the preceding pass and this fetch. The cause of those additional reads remains open.

Removing a resource ID while an older fetch was outstanding repeatedly scanned all prior invalidations. Only releasing a fetch can move the oldest outstanding timestamp. The revised cache records each invalidation once and prunes obsolete timestamps on release. With one held fetch and 50,000 single-ID removals, five paired optimized Swift runs measured 3,178.7 ms at the original baseline and 23.5 ms on the follow-up (135×). An independent comparison with the previous PR revision measured 3,186.1→21.3 ms. Both runs checked afterwards that a stale read could not repopulate the evicted item and that the unrelated item stayed cached. Reproduce with `python3 ios/scripts/perf/benchmark-resource-removals.py`. The timing excludes PhotoKit and I/O.

## Repository size

Run `python3 scripts/measure-codebase.py 80c9db9 HEAD` to compare committed trees. The total counts physical lines and bytes in regular UTF-8 text files, including generated text, tests, and documentation. Binary files and symlinks are excluded. A second count isolates authored product code and markup under the Apple app source directories, `website/src` and the browser scripts. It excludes the generated landing-page copies and the iOS developer scripts. Most of the overall reduction comes from generating identical catalogs and shared markup once per build.

Across 20 non-English homepage dictionaries, five sections now share 182 English keys, saving 106,516 net tracked bytes. Seven alternating clean generations measured 146.3 ms before and 165.4 ms after that change. Sharing another 47 keys in the hero, privacy, download and open-source sections saved a further 28,785 bytes. Across the two changes, all 5,220 resolved translation values, 20 generated homepage components and 458 production website files remained byte-identical. A translation edited in the shared source appeared in the running German page after reload.

The Mac photo and compression dictionaries share 111 more English keys across 20 languages, saving 73,957 tracked bytes. The planning, review and undo table removes another 151,434 repeated dictionary bytes across 289 keys and 5,780 values. A clean generation and the normal refresh each reproduced all 8,791,843 bytes of the Core, AppKit and Info.plist catalogs. The refresh left the source dictionaries unchanged.

## Localization parity

When generation replaced the tracked catalogs, all four outputs matched the Git baseline byte for byte across 21 languages. Generating the current catalogs and comparing them with the baseline found 48 changed translation values across nine iOS keys and fifteen languages. Twenty-two values correct the order of the completed and total counts in compression and Live Photo summaries for eleven languages. Twenty-three values correct the names for Photos and Full Access in recovery instructions. Two Hindi values now use the same swipe-session term as the rest of the feature. The Russian limited-access deck now says that no photos have been added, in line with the album recovery message. The app catalog has the same 910 keys, plural forms and extraction metadata. The Siri table, both Mac target catalogs and the separately generated Mac permission-prompt catalog match the baseline byte for byte. Removing 29 retired iOS phrases from the 20 translation dictionaries left the generated app and widget catalog unchanged. Sharing 112 Mac scan findings across 20 source dictionaries removed another 97,644 bytes, including the generator and its tests. The 2,240 translations and all three Mac output catalogs remained byte-identical after two regenerations. The follow-up also shares 281 cleanup phrases across 20 Mac dictionaries. Both Mac resource bundles and the permission catalog remained byte-identical, and changes to either shared translation table rebuilt the bundles. This saved a further 132,065 bytes including the tooling changes. Sharing 308 Monitor strings across 20 Mac dictionaries preserved all 6,160 translated values and the 8,791,843 bytes in the three Mac catalogs. The change saved 83,734 net tracked bytes. Both generation paths produced identical files. The table records the current SHA-256 digests.

| Catalog | Keys | SHA-256 |
|---|---:|---|
| iOS app/widget | 910 | `9c5c3d104ce505cb50872e880d522187da9c5590c5612e7b104df1e47c605b9e` |
| iOS Siri | 5 phrase sets | `93bccf09ed4e4d386b63d7e6c64d6d81c3dde2d1d63252fadf76983cf2511701` |
| Mac Core | 648 | `51fed1336bb3ede3a67b31ae6adda834f978f58fed5d4f809d597ca77ddd9838` |
| Mac AppKit | 1,430 | `a1d27560cadb5ee3ff554928a18779f0430c48e243dbba7f59b34f9f055ccc98` |
| Mac permission prompts and display name | 7 | `cf76d652709a31bd1f2fc689d1f03c7c8bf611c8d2a78f9b0bbc3ceee861ad2b` |

Generate both iOS catalogs with `node ios/scripts/localization/build-catalog.mjs`. For each Mac target, run `python3 macos/Scripts/localization/render-catalog.py MacOSCleanerCore -` or substitute `MacOSCleanerAppKit` or `InfoPlist` and pipe the output into `shasum -a 256`. Future translation edits should change these digests.

The [regression inventory](regression-inventory.md) maps the reachable history to properties, proofs, counterexamples and outstanding platform-dependent checks.
