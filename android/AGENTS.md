# TidyByte for Android

The native Android port of the iPhone app: Kotlin, Jetpack Compose, Material 3. One Gradle module
(`:app`), two flavors (`standard`, `google`), root package `com.sakshammittal.tidybyte`.

- What the app does: [`docs/android-prd.md`](../docs/android-prd.md). When the PRD and the build
  plan do not agree, the plan wins.
- Stories, status and the iOS parity table: [`FEATURE_TRACKER.md`](FEATURE_TRACKER.md).
- Build and signing: [`README.md`](README.md).
- Strings pipeline: [`scripts/localization/README.md`](scripts/localization/README.md).

## Working rules

- **Think first.** State your assumptions. When a change can delete or move user media, or can
  send data off the device, stop and ask.
- **Keep it small.** Write the minimum code for the story. Add no feature, option or abstraction
  that the story does not need.
- **Change only your files.** Stay in the packages that you own (see "Ownership"). Do not
  reformat or refactor other code.
- **Prove it.** Each story has acceptance tests in the tracker. Write them, and loop until
  `scripts/gate.sh` passes. Then commit.
- **Use current docs.** Use Context7 before you use a library API. Do not code an API from
  memory.

## Commands

Run every command from `android/`.

```sh
source scripts/env.sh                  # once per shell: JDK 21, ANDROID_HOME, emulator PATH, local.properties
scripts/gate.sh                        # the gate: run it before every commit
scripts/gate.sh --fast                 # the gate without lint, for quick loops
./gradlew testStandardDebugUnitTest --tests '*.SmokeComposeTest'               # one test class
./gradlew testStandardDebugUnitTest --tests '*.SmokeComposeTest.showsAppName'  # one test method
./gradlew assembleStandardDebug        # app/build/outputs/apk/standard/debug/app-standard-debug.apk
node scripts/localization/build.mjs    # regenerate the string resources, then commit them
scripts/check-boundary.sh --apk <apk>  # the no-network check on a built APK
```

Use only `Standard` variant tasks. A task for every variant (`assembleDebug`, `test`, `lint`,
`build`) also builds `google`, and the `google` build fails without `GOOGLE_OAUTH_CLIENT_ID`. This
is by design.

### The gate

`scripts/gate.sh` runs these steps in order. It stops at the first failure and prints
`GATE FAILED: <step>`. At the end it prints the time of each step and `GATE PASSED`.

| Step | Command | Fails when |
|---|---|---|
| `strings` | `node ../ios/scripts/localization/build-catalog.mjs` (rewrites `ios/Tidybyte/Resources/Localizable.xcstrings`), `node scripts/localization/build.mjs --check`, `node --test scripts/localization/` | A generated string file is out of date, or a strings test fails |
| `boundary` | `scripts/check-boundary.sh` | Network code outside `app/src/google`, a cross-feature import, or an unapproved library (see "Network and dependencies") |
| `delete` | `scripts/check-no-permanent-delete.sh` | A permanent delete (see "Safety rules") |
| `selfchecks` | The `--self-test` modes of `check-r8-rules.sh`, `check-manifest.sh`, `check-release-start.sh` and `release.sh` | A release script fails on its fixtures |
| `gradle` | `./gradlew assembleStandardDebug lintStandardDebug testStandardDebugUnitTest` | Build, lint or unit test failure. `--fast` skips lint |
| `google` | `./gradlew compileGoogleDebugKotlin testGoogleDebugUnitTest --tests '*googlephotos*'` with a dummy `GOOGLE_OAUTH_CLIENT_ID` | The `google` flavor does not compile, or a Google Photos test fails under it |
| `schema` | `git diff --exit-code -- app/schemas`, and no untracked file in `app/schemas` | The Room schema changed and is not staged or committed |

CI (`.github/workflows/android.yml`, Ubuntu) runs the gate, then `./gradlew assembleStandardRelease`
(unsigned), `scripts/check-boundary.sh --apk` on the release APK, `scripts/check-r8-rules.sh`, and
`scripts/check-manifest.sh --apk --deps` (the release manifest audit). `scripts/release.sh` runs the same
three checks on the signed release. CI runs when `android/`, the
iOS string catalog or `ios/scripts/localization/` changes. It is not a required check.

### Emulators (QA lane only)

Build agents do not start emulators. They test on the JVM. Only the QA lane runs an emulator.

- Run one emulator at a time. The machine has 24 GB of RAM, and build agents share it.
- Use only these AVDs: `tb30` (API 30), `tb34` (API 34), `tb36` (API 36), `tb36aosp` (API 36, no
  Google APIs).
- Never start, change or delete `talkies_api36`. It belongs to another project.
- Use the fixed port 5580, so the serial is always `emulator-5580`. Give `-s emulator-5580` to
  every `adb` command.

```sh
emulator -avd tb36 -port 5580 -no-window -no-audio -no-boot-anim -no-snapshot-save &
adb -s emulator-5580 wait-for-device
adb -s emulator-5580 shell getprop sys.boot_completed   # repeat until it prints 1
./gradlew installStandardDebug
adb -s emulator-5580 emu kill                            # stop it when you are done
```

## Package layout

All packages are under `com.sakshammittal.tidybyte`, in `app/src/main/kotlin/com/sakshammittal/tidybyte/`.

| Package | Contents |
|---|---|
| `app` | `TidyApplication`, `MainActivity` (an `AppCompatActivity`), `AppContainer` (manual DI), the root scaffold |
| `app.navigation` | `Route.kt`, deep links, session gate, ID handoff |
| `core.media` (`.api`, `.consent`) | MediaStore queries, asset keys, detection rules, trash, moves, access |
| `core.data` (`.api`, `.db`, `.prefs`, `.scan`) | Room, DataStore preferences, saved scans, cleanup ledger, compression journal |
| `core.analysis` (`.api`, `.image`) | Image math, hashes, LiteRT embedder, ML Kit wrappers, quality score |
| `core.designsystem` | Theme, tokens, motion, shared components |
| `core.platform` | Haptics, formatters, logging |
| `core.work` | WorkManager workers: library monitor, snapshots, compression, reminders |
| `feature.*` | One package per screen group: `swipe`, `cleanup`, `storage`, `activity`, `settings`, `onboarding`, `googlephotos` |
| `widget` | Glance widget and launcher shortcuts |

Boundaries, checked by `scripts/check-boundary.sh`:

- A feature is the first segment after `feature.`. Code in `feature.cleanup.duplicates` can import
  `feature.cleanup.common`. Code in `feature.storage` cannot import `feature.cleanup`.
- Features talk to each other only through `core` and `app.navigation`.
- `core` never imports `feature`.

## Frozen files and contract commits

These files are frozen after Wave 0:

- `settings.gradle.kts`, `gradle/libs.versions.toml`, `app/build.gradle.kts`
- Every `AndroidManifest.xml`
- `Route.kt` and `AppContainer.kt`
- The Room entities and `TidyDatabase`
- The theme (`core.designsystem` theme files)
- Every `*.api` package

Only the orchestrator changes a frozen file. It does this between waves, in a "contract commit" on
`feat/android`, and merges that commit into every branch. If you need a change to a frozen file,
do not make it in your branch. Write a contract change request (CR) in your report: the file, the
change, and why your story needs it. Code against the current contract until the CR lands.

## Ownership

Each agent owns its packages, the tests under the same packages, its
`scripts/localization/strings/<feature>.json` file, and the `strings_<feature>.xml` that the build
generates from it. Do not change files that another lane owns. Owners come from the tracker
(Wave column: wave number and lane A, B or C).

| Package | Stories (wave and lane) |
|---|---|
| `app`, `app.navigation`, `core.platform`, every `*.api`, `core.data.db` entities | AND-01, AND-02 (Wave 0) |
| `core.media` queries and detection rules | AND-03 (1A) |
| `core.media.trash` | AND-04 (1A) |
| `core.media.move`, `core.media.access` | AND-05, AND-06 (2A) |
| `core.data` stores, `core.data.journal` | AND-07, AND-08 (1B) |
| `core.analysis.image`, `core.analysis` embedder | AND-10, AND-49 (1C) |
| `core.analysis.ml`, `core.analysis.quality` | AND-11, AND-12 (2C) |
| `core.designsystem` components | AND-13 (1C). The theme is Wave 0 and frozen |
| `core.media.monitor` | AND-09 (1C) |
| `core.work.snapshot` | AND-38 (2C) |
| `core.work.compression`, `core.work.reminder` | AND-33, AND-41 (4C) |
| `feature.swipe.home`, `feature.swipe.deck` | AND-14, AND-15 (2B) |
| `feature.swipe.session` | AND-16, AND-19 (3A) |
| `feature.swipe.album`, `feature.swipe.completion` | AND-17, AND-18 (4A) |
| `feature.swipe.decks` | AND-20 (5B) |
| `feature.cleanup.common` | AND-21 (2A) |
| `feature.cleanup.home`, `.largefiles`, `.screenrecordings`, `.screenshots` | AND-22, AND-26, AND-28, AND-29 (3B) |
| `feature.cleanup.duplicates`, `.bursts` | AND-23, AND-27 (3C) |
| `feature.cleanup.similar`, `.blurry` | AND-24, AND-25 (4B) |
| `feature.cleanup.textphotos` | AND-30 (4C) |
| `feature.cleanup.smartcategories`, `.videocompression` | AND-31, AND-35 (5A) |
| `feature.cleanup.photocompression` | AND-36 (5B) |
| `feature.cleanup.chatmedia`, `.motionphotos` | AND-32, AND-34 (5C) |
| `feature.onboarding` | AND-43 (4A) |
| `feature.storage`, `feature.activity` | AND-37, AND-50, AND-39 (6A) |
| `feature.settings` | AND-40, AND-42 (6B) |
| `widget` | AND-44, AND-45 (6B) |
| `feature.googlephotos`, `app/src/google` | AND-46 (6C) |
| `res/values-*` translations | AND-47 (7A) |
| Release build config, `docs/PLAY_LISTING.md` | AND-48 (7B) |

## Network and dependencies

The root rule is: no analytics, ads, accounts, crash reporters or third-party SDKs, and no
network. The Android app has one exception, the `google` flavor.

- **`standard` (the release build).** No network. `app/src/standard/AndroidManifest.xml` removes
  `INTERNET` and `ACCESS_NETWORK_STATE`, which libraries declare. CI runs
  `scripts/check-boundary.sh --apk` on the release APK: `aapt2 dump permissions` must show no
  `INTERNET` line (SAFE-12).
- **Play Billing (tips).** The Buy Me a Coffee tips use `com.android.billingclient:billing-ktx`.
  Billing talks to the Play Store app over IPC, so `standard` still has no `INTERNET`. It adds
  `com.android.vending.BILLING`, and `scripts/check-manifest.sh --deps` allows no other billing library.
- **ML Kit metrics.** ML Kit sends usage metrics through the `datatransport` CCT backend. Both
  flavors remove that backend in `app/src/main/AndroidManifest.xml`.
- **`google` (Google Photos).** Adds `INTERNET`, `play-services-auth` and `androidx.browser`. The
  build fails unless `GOOGLE_OAUTH_CLIENT_ID` is set, and the source is hidden unless the client ID
  is set and Play services is present. Network code goes only in `app/src/google`. The app talks
  to Google only after the user signs in to Google Photos: the OAuth exchange and the Google Photos
  API calls that the user starts (PRD §8). Signed out, the app sends nothing (SAFE-12).

Approved libraries. `scripts/check-boundary.sh` fails on any other entry in
`gradle/libs.versions.toml`, and on a dependency that a build file declares outside the catalog.

| Group or coordinate | Use | Flavors |
|---|---|---|
| `androidx.*` | Compose, Material 3, Navigation 3, Room, DataStore, WorkManager, Glance, Media3, heifwriter, exifinterface, appcompat, AndroidX Test | both (`androidx.browser`: `google` only) |
| `com.google.mlkit` | Text recognition, image labeling, face detection (bundled models) | both |
| `com.google.ai.edge.litert` | LiteRT runtime for the image embedder | both |
| `com.google.android.play:review` | In-app review prompt | both |
| `com.android.billingclient:billing-ktx` | Buy Me a Coffee tips: consumables `tip.small`, `tip.medium`, `tip.large` | both |
| `com.google.android.gms:play-services-auth` | Google sign-in for Google Photos | `google` only (`googleImplementation`) |
| `org.jetbrains.kotlinx`, `org.jetbrains.kotlin` | Coroutines, serialization | both |
| `com.google.devtools.ksp`, `com.android.tools.build` | Build tools | build only |
| `junit`, `org.robolectric` | JVM tests | tests only (`testImplementation`) |

Approved Gradle plugin IDs: `com.android.*`, `org.jetbrains.kotlin.*`, `com.google.devtools.ksp`
and `androidx.*` (Room).

To propose a new library, do not add it in your branch. Write a CR in your report with:

1. The coordinate and version, and what it does for your story.
2. The flavors that need it.
3. Its dependency tree: `./gradlew :app:dependencies --configuration standardReleaseRuntimeClasspath`.
   Name any transitive dependency that is not on the list above (for example `datatransport`,
   `firebase`, `play-services`).
4. Any permission, service or network code that it adds to the merged manifest.
5. The change in release APK size.

The orchestrator decides. If it approves, it adds the library in a contract commit and adds the
group to `scripts/check-boundary.sh`.

## Safety rules

The acceptance tests are in [PRD §12](../docs/android-prd.md#12-safety-contract-acceptance-tests).
Each must pass before release. In short:

- **Trash only (SAFE-04).** Delete user media only with `MediaStore.createTrashRequest`, in chunks
  of 2,000. Never call `ContentResolver.delete`, `createDeleteRequest`, `File.delete` or
  `deleteRecursively` on user media. `scripts/check-no-permanent-delete.sh` enforces this. Only the
  app's own files (pending or not-smaller compression output in `filesDir` or `cacheDir`) can go
  in `scripts/permanent-delete-allowlist.txt`, one line each, with a reason. The allowlist is a
  frozen file: request an entry as a CR in your report, and the orchestrator adds it.
- **Nothing before confirm (SAFE-03, SAFE-14).** No trash and no move happens before the user
  confirms. Moves wait in the queue until the session ends.
- **Check the fingerprint again** just before each trash or move. A mismatch drops the item (SAFE-07,
  SAFE-14).
- **Credit only confirmed removals (SAFE-07, SAFE-09).** After each consent, query MediaStore again
  and credit only the items that are gone. A cancel keeps the marks (SAFE-08).
- **Never auto-select a favorite or the keeper (SAFE-05, SAFE-06).**
- **Compression keeps the original** when the result is not smaller (SAFE-10), and the journal
  recovers after a crash at every step (SAFE-11).
- **No network** in `standard` (SAFE-12).
- **Spikes first.** Do not rely on a platform behaviour before its spike passes (PRD "Contract
  spikes").

## Spike results

Full evidence: `docs/SPIKES.md`. Wave 0 results (2026-12-04, emulators tb30, tb36, tb36aosp):

| Spike | Result | Rule for code |
|---|---|---|
| SP1 trash | PASS API 30, 36 | Chunks of 2,000 (API 36 throws above that; API 30 does not, so chunk on every level). `MATCH_ONLY` lists trashed items in a fresh process: no `trashed_item` table. Back does not close the dialog. |
| SP2 MANAGE_MEDIA | PASS API 36 | Trash and restore are dialog-free with `MANAGE_MEDIA`. Write (move) also needs `ACCESS_MEDIA_LOCATION`. Favorite shows no dialog, but still launch it through `ConsentLauncher` and handle `RESULT_CANCELED`. |
| SP3 move | PASS API 30, 36 | One `createWriteRequest`, then a `RELATIVE_PATH` update. `_ID` does not change. No copy-then-trash. |
| SP7 no network | PASS standard flavor | No `INTERNET`, no CCT backend. ML Kit works offline on AOSP. Open: telemetry through Play services (`service.zap`), see SP7b. |
| SP7b ML Kit telemetry | PASS release harness, tb36 and tb36aosp | Release R8 rules strip ML Kit Play services telemetry; MlKitTelemetryRulesTest fails on any ML Kit version bump; rerun SP7b on the plain release build after AND-11 lands. |
| SP8 embedder | PASS (crops PARTIAL) | `com.google.ai.edge.litert:litert:1.4.2` (2.x pulls Play services). Model `assets/models/mobilenet_v3_small.tflite`. Cosine >= 0.94 near duplicate, >= 0.90 similar (synthetic fixtures; recalibrate in AND-49). dHash Hamming <= 10 is the burst rule only: with no embedder, visual Duplicates and Similar find no groups and count the photos as skipped. |
| SP12 locales | PASS API 30, 36 | `ar`, `iw` RTL; `zh-Hans`, `pt-BR` resolve; system zh-CN picks `b+zh+Hans`. |

QA harness notes: `connectedStandardDebugAndroidTest` uninstalls the app after each run, so consent
spikes run through `am instrument`. Consent dialog selectors are in `docs/SPIKES.md`.

## Large libraries

The app must stay fast on 25,000 items: the first swipe card in less than 2 s, the full query in
less than 1.5 s, and a warm thumbnail p95 of less than 30 ms (SP6).

- Use one projected cursor. Make no per-item `ContentResolver` call in a listing.
- Report progress at most once per percent.
- Make thumbnail decodes cancellable.
- Patch lists from `LibraryChange` IDs. Do not query the library again.

## Strings

- Every user-facing string comes from a string resource. Do not hard-code UI text.
- For an iOS string, use `R.string.<name>` from `strings_ios.xml`. Find the name in
  `scripts/localization/ios-names.json`. Use `pluralStringResource` for plurals.
- Put Android-only strings in `scripts/localization/strings/<feature>.json`. Each name starts with
  `<feature>_`. A new string can be `"draft": true` (English only). The release gate allows no
  drafts.
- Then run `node scripts/localization/build.mjs` and commit the JSON file and the generated XML.
- Never edit a generated file (`strings_*.xml`, `xml/locales_config.xml`). Each one starts with
  `Generated by scripts/localization/build.mjs`.
- Do not use em dashes in English text. The strings check fails on them.

Details: [`scripts/localization/README.md`](scripts/localization/README.md).

## Testing

- Test on the JVM by default: JUnit 4 with Robolectric, in `app/src/test/kotlin/`, in the same
  package as the code.
- For Compose UI tests, use `createComposeRule` from `androidx.compose.ui.test.junit4.v2` and
  `@RunWith(AndroidJUnit4::class)`. `app/src/test/kotlin/com/sakshammittal/tidybyte/app/SmokeComposeTest.kt`
  is the model.
- Code against the Wave 0 fakes, not against MediaStore.
- Use the test names in the tracker and in PRD §12, so the QA lane can find them.
- Instrumented tests (`app/src/androidTest/`) are for the QA lane only. Build agents do not run
  them.

## Shortcuts

When you take a shortcut with a known limit, put a comment on it in this form, and list it in your
report:

```kotlin
// shortcut: <the limit>, <when to upgrade>
```

Example: `// shortcut: groups bursts by filename only, add the dHash check when SP11 data lands`.
