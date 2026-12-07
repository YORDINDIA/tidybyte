# Performance and verification

The baseline for all comparisons is `80c9db9582027c9842c0a65bb4597dc54c59e225`.

## Timings

| Workload | Before | After | Speedup |
|---|---:|---:|---:|
| iOS swipe review, keep 13,500 of 27,000 marked photos | 17,754.4 ms | 18.0 ms | 985× |
| iOS visual duplicate candidate generation, 27,000 dispersed hashes | 888.1 ms | 320.8 ms | 2.77× |
| iOS visual duplicate candidate generation, 27,000 clustered hashes | 18,339.0 ms | 1,865.4 ms | 9.83× |
| Mobile homepage, cold largest contentful paint | 952 ms | 656 ms | 1.45× |
| Mobile homepage, browser layout CPU time | 639.4 ms | 207.3 ms | 3.08× |

The iOS figures are medians of five alternating optimized Swift runs on Linux. The harness compiles the production methods for each revision and compares results. Review includes list, size and undo updates. Asset fetching, Vision, disk, rendering and simulator startup fall outside these timings.

The website figures are medians of nine paired cold Chromium loads per version with a 390 × 844 viewport, 2× device pixel density, 4× CPU slowdown, 40 ms latency, 4 Mbps bandwidth, Brotli and the default motion preference. With reduced motion, cold LCP fell from 928 ms to 668 ms. On the homepage cleanup demo, 16 clicks triggered 32 synchronous layouts before and 16 after. Website latency varies with network, device and content. A 100× cold-load improvement on this profile would require LCP within 9.52 ms. The configured 40 ms request latency alone exceeds that budget on a fresh navigation.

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
```

## Repository size

Run `python3 scripts/measure-codebase.py 80c9db9 HEAD` to compare committed trees. The total counts physical lines and bytes in regular UTF-8 text files, including generated text, tests, and documentation. Binary files and symlinks are excluded. A second count isolates authored product code and markup under the Apple app source directories, `website/src` and the browser scripts. It excludes the generated landing-page copies and the iOS developer scripts. Most of the overall reduction comes from generating identical catalogs and shared markup once per build.

## Localization parity

The generated iOS app/widget, Siri, Mac Core and Mac AppKit String Catalogs each matched their Git baseline byte for byte across all 21 languages. This covers the complete key sets, translated and fallback values, plural forms, extraction metadata and symbol settings. The table records the SHA-256 digests.

| Catalog | Keys | SHA-256 |
|---|---:|---|
| iOS app/widget | 910 | `1793e22c9016655b22388cccfcd12fbfa7f999cfbc13265622ab5d7f04f5e768` |
| iOS Siri | 5 phrase sets | `93bccf09ed4e4d386b63d7e6c64d6d81c3dde2d1d63252fadf76983cf2511701` |
| Mac Core | 648 | `51fed1336bb3ede3a67b31ae6adda834f978f58fed5d4f809d597ca77ddd9838` |
| Mac AppKit | 1,430 | `a1d27560cadb5ee3ff554928a18779f0430c48e243dbba7f59b34f9f055ccc98` |

Generate both iOS catalogs with `node ios/scripts/localization/build-catalog.mjs`. For each Mac target, run `python3 macos/Scripts/localization/render-catalog.py MacOSCleanerCore -` or substitute `MacOSCleanerAppKit` and pipe the output into `shasum -a 256`. Future translation edits should change these digests.

The [regression inventory](regression-inventory.md) maps the reachable history to properties, proofs, counterexamples and outstanding platform-dependent checks.
