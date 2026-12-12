# AGENTS.md

This repository is a monorepo with three products. Each folder builds on its
own. Run a folder's commands from inside that folder.

| Folder | Product | Read first |
|---|---|---|
| `ios/` | iPhone and iPad app (Swift, SwiftUI, XcodeGen) | `ios/AGENTS.md` |
| `macos/` | Mac app (SwiftPM, Swift 6) | `macos/AGENTS.md` |
| `android/` | Android app (Kotlin, Jetpack Compose, Gradle) | `android/AGENTS.md` |
| `website/` | Marketing site (Astro, Tailwind) | `website/DEPLOY_CHECKLIST.md` |

Toolchain: Xcode 26+ (CI pins `Xcode_26.3`), XcodeGen, Node 22.12+, macOS 26
on Apple silicon.

## Commands

Run these from inside each folder:

- `ios/`: `xcodegen generate` first — the `.xcodeproj` is not in git, so
  regenerate it after any `project.yml` change. Build and test with
  `xcodebuild -project Tidybyte.xcodeproj -scheme Tidybyte -destination
  'platform=iOS Simulator,name=<installed iPhone>' CODE_SIGNING_ALLOWED=NO`.
  Boot only one iPhone simulator. Layouts must also work on iPad and iPhone
  Duo, but check those sizes from that one iPhone; do not boot a device per
  size (see "Testing devices" in `ios/AGENTS.md`).
  Release, App Store, and creatives tooling is npm scripts in
  `ios/package.json` (`npm run growth`, `archive`, `publish:*`); there is no
  fastlane.
- `macos/`: `swift build`, `swift test`, `swift run Tidybyte`. Lint with
  `swiftlint lint --strict --baseline .swiftlint-baseline.json` — the baseline
  hides old violations, so don't add new ones. `Scripts/build-app.sh` and
  `Scripts/package-release.sh [direct|app-store]` build and sign releases.
- `website/`: `npm ci && npm run dev` (port 4321), `npm run build`, and
  `npm run check` (asset-hash, SEO, and OG-card verification) before pushing.

## Conventions

- Apple frameworks only; no third-party dependencies, network calls,
  analytics, or accounts in the apps. Exception: the Buy Me a Coffee tips
  (`tip.small`, `tip.medium`, `tip.large`) use StoreKit on iOS and Play
  Billing on Android.
- The Mac app's exceptions (Sparkle updates, the opt-in AI gateway) are listed
  in `macos/AGENTS.md` under "Network and dependencies".
- Strict concurrency everywhere — fix warnings, don't silence them. macOS
  targets are Swift 6: services are actors, state is `@Observable`.
- Both Apple apps ship 21 languages through String Catalogs. Edit their translation
  sources and run the platform's localization refresh. iOS generates its app
  catalog for the app and widget, and keeps Siri phrases in `AppShortcuts.xcstrings`.
  SwiftPM generates separate resource bundles for the Mac Core and AppKit targets.
- Layout reads the window or view size, never the device — enforced on iOS by
  `npm run check:duo`.
- iOS library loading must stay fast on 25,000+ item libraries. Read
  `ios/docs/large-library-performance.md` before you change
  `PhotoLibraryService` or anything that loads the whole library.
- Squash merges; the PR title becomes the commit message.

## Links between folders

- `ios/scripts/growth/build-assets.mjs` reads the Fredoka fonts from
  `website/public/assets/fonts/`.
- `ios/Tidybyte/Scripts/GenerateAppIcon.swift --sync-site` writes the site icons
  to `website/public/assets/img/`. Run it from `ios/`.
- The Mac app's Sparkle feed is `https://tidybyte.yord.si/mac/appcast.xml`.
  The site serves it from `website/public/mac/appcast.xml`. Replace that file
  with the `appcast.xml` that `macos/Scripts/package-release.sh` writes for each
  release.
- `android/scripts/localization/build.mjs` reads `ios/scripts/localization/*.mjs`
  and `ios/Tidybyte/Resources/Localizable.xcstrings`. A change to either can fail
  the Android strings check, so `.github/workflows/android.yml` also runs on them.
- Netlify builds the site from `website/`. The root `netlify.toml` sets
  `base = "website"`.

## CI

- `.github/workflows/ci.yml`: `build-and-test` (iOS) and `site` (website). Both
  are required checks on `main`, so they run on every pull request.
- `.github/workflows/growth.yml`: iOS App Store creatives, when their inputs
  change.
- `.github/workflows/macos.yml`: the Mac app, when `macos/` changes.
- CI compares iOS localization keys and the tracked Info.plist catalog
  after refresh. The site checks its extracted translation strings and builds
  the localized pages. Growth manifests must match the rendered creatives.
- The `site` job also runs `ios`'s `npm run check:duo` on Linux, so a
  website-only PR can fail on iOS layout rules.
- `macos.yml` also builds the `tidybyte-mcp` server, runs
  `Scripts/mcp-e2e.py`, builds the `APP_STORE=1` variant, and fails if it
  links Sparkle.

## Releases

- iOS: tags `v*`, published through App Store Connect (`ios/scripts/publish/`).
- Mac: tags `mac-v*`, a notarized DMG on GitHub Releases plus the appcast above.
