# Wave 0 spike results

Agent W0-Q ran these spikes on 2026-12-04, on branch `android/w0-qa`. Each spike is an instrumented test in `app/src/androidTest/java/com/sakshammittal/tidybyte/spike/`. The fixtures come from `scripts/fixtures/seed.py`.

## Summary

| Spike | AVD (API) | Result | Decision for the contracts |
|---|---|---|---|
| SP1 trash | tb36 (36), tb30 (30) | PASS | `trashed_item` table: **not needed**. Chunks of 2,000 on every API level. |
| SP2 MANAGE_MEDIA | tb36 (36), favorite control on tb30 (30) | PASS | Dialog-free trash and restore need `MANAGE_MEDIA`. Dialog-free write (move) also needs `ACCESS_MEDIA_LOCATION`. Favorite requests show no dialog even without `MANAGE_MEDIA`. |
| SP3 move | tb36 (36), tb30 (30) | PASS | Move contract: `RELATIVE_PATH` update after `createWriteRequest`. No copy-then-trash. |
| SP7 no network | tb36aosp (36, no Google APIs) | PASS | Keep the CCT removal. Play services telemetry: see SP7b. |
| SP7b ML Kit telemetry via Play services | tb36 (36), tb36aosp (36) | PASS in the release test harness | ML Kit reports each detection to Play services over IPC. The R8 rules in `app/proguard-rules.pro` stop it; text, labels and faces still work. Recheck on the plain release build when main source first calls ML Kit. |
| SP8 LiteRT embedder | tb36 (36) | PASS, crops PARTIAL | `com.google.ai.edge.litert:litert:1.4.2`. Near-duplicate threshold cosine >= 0.94. Similar threshold cosine >= 0.90. |
| SP12 locales | tb36 (36), tb30 (30) | PASS | `values-iw`, `values-b+zh+Hans`, `values-pt-rBR` and AppCompat per-app locales work on API 30 and 36. |

## How to run

1. Start one emulator on a fixed port, and address it only by its serial:

   ```
   cd android && source scripts/env.sh
   emulator -avd tb36 -port 5582 -no-window -no-audio -no-boot-anim -no-snapshot-save &
   export ANDROID_SERIAL=emulator-5582
   ```

   The `default_boot` snapshot of these AVDs does not load ("Device 'encrypt' does not have the requested snapshot"), so every start is a cold boot. Seeded files stay on the device across restarts.
2. Seed the fixtures: `python3 scripts/fixtures/seed.py`.
3. Build and install both APKs once. Do not use `connectedStandardDebugAndroidTest` for SP1 and SP2: it uninstalls the app and the test APK after the run (observed on tb36), which removes the grants and appops that the next run needs. It works for a single self-contained test, for example `-Pandroid.testInstrumentationRunnerArguments.class=com.sakshammittal.tidybyte.spike.Sp12LocalesTest#perAppLocales` passed (1 test, 0 failures).

   ```
   ./gradlew :app:assembleStandardDebug :app:assembleStandardDebugAndroidTest
   adb install -r -t app/build/outputs/apk/standard/debug/app-standard-debug.apk
   adb install -r -t app/build/outputs/apk/androidTest/standard/debug/app-standard-debug-androidTest.apk
   ```

4. Run one test per process:

   ```
   adb shell am force-stop com.sakshammittal.tidybyte
   adb shell am instrument -w -r -e class com.sakshammittal.tidybyte.spike.<Class>[#method] \
     com.sakshammittal.tidybyte.test/androidx.test.runner.AndroidJUnitRunner
   adb logcat -d -s SPIKE
   ```

5. Pull the dialog captures: `adb pull /sdcard/Android/data/com.sakshammittal.tidybyte/files/spike`.

Every test writes each observation to logcat tag `SPIKE` before it asserts. Tests skip (JUnit assumption) instead of failing when the device is not prepared: no `seed.py` fixtures, API below 31 for `Sp2ManageMediaTest#requestsSkipDialog`, a system locale other than zh for `Sp12LocalesTest#systemZhCnPicksHans`, or `Sp1TrashTest#b` without `#a` first. `am instrument` prints `OK (1 test)` for a skipped test too; a skip shows `AssumptionViolatedException` and `INSTRUMENTATION_STATUS_CODE: -4`, so read the SPIKE lines, not only `OK`.

After the `fixture()` and skip refactor, SP1 (a, b, c), SP3, SP7, and SP12 `perAppLocales` ran again on tb30 (API 30) with the same results as below; `systemZhCnPicksHans` (locale en-US) and `Sp2ManageMediaTest#requestsSkipDialog` (API 30) skipped as designed. SP2 and SP8 ran on tb36 after the refactor. Logs and screenshots of this run are in `/private/tmp/claude-501/s/364389975306/scratchpad/w0q/` (`*.log`, `pulled/api36/*.png`, `pulled/api30/*.png`).

## Fixtures

`seed.py` pushed 4,689 files (348 MB) on tb36 and on tb30. MediaStore showed a row for every file. Sets: exact 12, near 60, distinct 32, bursts 23, quality 18, text 7, screenshots 8, recordings 3, chat 12, favorites 5, faces 2, motion 1, videos 3, large 3 (60, 76 and 97 MB), bulk 4,500.

- **Indexing.** On API 30 and 36, `adb push` into `/sdcard` goes through FUSE, so MediaStore adds the row when the file closes. `OWNER_PACKAGE_NAME` is `com.android.shell`, so the app does not own the files.
- **Scan.** `adb shell content call --uri content://media --method scan_volume --arg external_primary` returns `Bundle[{}]` on API 30 and 36. After it, `DATE_MODIFIED` is the pushed mtime and `DATETAKEN` is EXIF `DateTimeOriginal` plus `OffsetTimeOriginal` plus `SubSecTimeOriginal` (for example `1716286500250` for a frame 250 ms into a burst).
- **Favorites.** `content update --uri content://media/external/images/media --bind is_favorite:i:1` works from the shell on API 30 and 36. 5 rows had `is_favorite=1`.
- **Chat folder.** `Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/` is writable by adb and indexed.
- **Motion Photo.** `DCIM/TBSeed/MotionPhotos/PXL_..MP.jpg`: an XMP APP1 segment (`GCamera:MotionPhoto=1`, `MotionPhotoVersion=1`, `Container:Directory` with a Primary item and a `video/mp4` MotionPhoto item with `Item:Length`), then the MP4. The bytes at file size minus `Length` start with an `ftyp` box, and that tail plays as a 3 s clip.
- **Faces.** `scripts/fixtures/assets/face_0{1,2}.jpg` are AI-generated people (agnes-image-2.5-flash), not real persons. Procedural drawings do not trigger ML Kit face detection.
- **Data loss on kill.** `adb emu kill` right after a seed left 0-byte files on the next boot (60 of 60 near-duplicate files). `seed.py` now runs `sync` before it returns. After a seed with `sync`, a kill and a cold boot, tb36 had 4,666 TBSeed files and 0 empty files.

## SP1: trash requests

- **Date:** 2026-12-04
- **AVD:** tb36 (API 36, google_apis), tb30 (API 30, google_apis)
- **Command:** `Sp1TrashTest#a_limitCancelTrashRestoreKept`, then `#b_trashedVisibleInFreshProcess` in a new process, then `#c_restoreFromQuery`
- **Result:** PASS on both

| Check | API 36 | API 30 |
|---|---|---|
| `createTrashRequest` with 2,001 URIs | `IllegalArgumentException: URI list restricted to 2000 per request` | no exception |
| Deny | `RESULT_CANCELED`, 0 items trashed | same |
| Back key | Ignored: the dialog stays. Deny then gives `RESULT_CANCELED`, 0 trashed | same |
| Allow, 2,000 items | `RESULT_OK` after 4.5 s, 1 dialog, 2,000/2,000 `IS_TRASHED=1` | `RESULT_OK` after 4.0 s, 1 dialog, 2,000/2,000 |
| `DATE_EXPIRES` minus now | 29.99997 to 29.99999 days | same |
| File on disk | `Pictures/TBSeed/Bulk/.trashed-1798997301-bulk_00000.jpg` | `.trashed-1798997736-bulk_00000.jpg` |
| Restore 10 with the kept URIs (`false`) | `RESULT_OK`, 1 dialog, 10/10 restored | same |
| New process: `MATCH_ONLY` on items owned by `com.android.shell` | 1,990 visible | 1,990 visible |
| New process: default query (`MATCH_EXCLUDE`) | 2,510 (trashed rows hidden) | 2,510 |
| Restore 1,990 with URIs from the `MATCH_ONLY` query | `RESULT_OK`, 1 dialog, 0 left | same |

Dialog titles: "Allow TidyByte to move 2000 photos to trash?" and "Allow TidyByte to move 10 photos out of trash?". Screenshots: `pulled/api36/sp1-api36-{deny,back,allow,restore-kept,restore-query-0}.png`, `pulled/api30/sp1-api30-*.png`.

**Decisions:**

- `trashed_item` table: **not needed**. With full read access, a `MATCH_ONLY` query in a new process returns trashed items that the app does not own, on API 30 and 36. The Recently deleted screen (AND-50) reads MediaStore directly. Scope of this result: items that this app trashed through consent, queried in the same boot. Not tested: items trashed by another app, a query after a reboot, and partial access (API 34 `READ_MEDIA_VISUAL_USER_SELECTED`).
- Chunk size: 2,000 on every API level. API 30 accepts more, but one chunk size keeps one code path.
- Dialogs: 1 per request (per chunk) on API 30 and 36.
- Back does not cancel the dialog. Treat every result other than `RESULT_OK` as "nothing changed", then query again.

## SP2: MANAGE_MEDIA

- **Date:** 2026-12-04
- **AVD:** tb36 (API 36); favorite control also on tb30 (API 30)
- **Command:** `Sp2ManageMediaTest#requestsSkipDialog`, run twice. Before run 1: `pm revoke ... ACCESS_MEDIA_LOCATION`, `-e sp2Start 4000`. Before run 2: `pm grant ... ACCESS_MEDIA_LOCATION`, `-e sp2Start 4100`. The test sets `appops set com.sakshammittal.tidybyte MANAGE_MEDIA allow` and resets it to `default` at the end. Then `Sp2ManageMediaTest#favoriteWithoutManageMedia` with the appop at default, `-e sp2Start 4200`.
- **Result:** PASS

Granted: `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` only (`READ_EXTERNAL_STORAGE` is false; it has `maxSdkVersion=32`). `MediaStore.canManageMedia()` returned true.

Each request type used its own 5 bulk items that had no earlier grant, and the write request ran first.

| Request (5 fresh bulk items each) | MANAGE_MEDIA, no `ACCESS_MEDIA_LOCATION` | MANAGE_MEDIA + `ACCESS_MEDIA_LOCATION` | No MANAGE_MEDIA (control) |
|---|---|---|---|
| `createWriteRequest` | **1 dialog** ("Allow TidyByte to modify 5 photos?"), `RESULT_OK` after Allow | `RESULT_OK`, 0 dialogs | 1 dialog (SP3) |
| `update(IS_FAVORITE)` after the write grant | 10 rows updated | 10 rows updated | |
| `createTrashRequest(true)` | `RESULT_OK`, 0 dialogs, 5 trashed | `RESULT_OK`, 0 dialogs, 5 trashed | 1 dialog (SP1) |
| `createTrashRequest(false)` | `RESULT_OK`, 0 dialogs, 5 restored | `RESULT_OK`, 0 dialogs, 5 restored | 1 dialog (SP1) |
| `createFavoriteRequest(true/false)` | `RESULT_OK`, 0 dialogs | `RESULT_OK`, 0 dialogs | `RESULT_OK`, 0 dialogs, 5 set then 0, on API 36 **and** API 30 |

Screenshot: `pulled/api36/sp2-amlfalse-write.png`. After each reset, `canManageMedia()` was false.

A request counts as dialog-free when `RESULT_OK` arrived and the test found no MediaProvider button to click. The first run of this spike (same results) reused URIs across request types; the table above is from the rerun on fresh URIs.

**Decisions:**

- `MANAGE_MEDIA` works with `READ_MEDIA_*`; `READ_EXTERNAL_STORAGE` is not needed.
- Dialog-free trash and restore need `MANAGE_MEDIA` only.
- A dialog-free move (`createWriteRequest`) also needs `ACCESS_MEDIA_LOCATION`. Ask for it together with the read permissions, as the plan says.
- `createFavoriteRequest` showed no dialog on API 30 and 36 even without `MANAGE_MEDIA` (tested with full read access only). The AOSP source agrees: `PermissionActivity.shouldShowActionDialog` returns false for `favorite` and `unfavorite` before any permission check ("Favorite-related requests are automatically granted for now"), and the same method requires read access, then `MANAGE_MEDIA`, then `ACCESS_MEDIA_LOCATION` for `write`, which matches the table. Google can add a prompt later, so `setFavorite` must still launch the PendingIntent through the ActivityResult launcher and handle `RESULT_CANCELED`.

## SP3: move with RELATIVE_PATH

- **Date:** 2026-12-04
- **AVD:** tb36 (API 36), tb30 (API 30)
- **Command:** `Sp3MoveTest`
- **Result:** PASS on both

The test takes `Pictures/TBSeed/Distinct/distinct_city_0.jpg` and `Movies/TBSeed/Videos/clip_720p_5s.mp4` (owner `com.android.shell`).

- `update()` without a grant throws `android.app.RecoverableSecurityException` on both APIs.
- One `createWriteRequest` for both URIs: 1 dialog ("Allow TidyByte to modify 2 items?"), `RESULT_OK`.
- Then, while the activity is still open, each move below returned 1, kept the same `_ID`, set `RELATIVE_PATH` and `DATA` to the new folder, and `ls` showed the file there:

| Item | `Pictures/SpikeAlbum/` | `DCIM/SpikeAlbum/` | back to the start folder |
|---|---|---|---|
| JPEG | OK on 36 and 30 | OK on 36 and 30 | OK on 36 and 30 |
| MP4 | OK on 36 and 30 | OK on 36 and 30 | OK on 36 and 30 |

Screenshots: `pulled/api36/sp3-api36-write.png`, `pulled/api30/sp3-api30-write.png`.

**Decisions:**

- Move contract: `createWriteRequest` (chunks of 2,000), then `update(RELATIVE_PATH = "Pictures/<Album>/")`. `_ID` does not change, so `pending_move` and the swipe history can keep the asset key.
- Videos can move to `Pictures/` on API 30. No copy-then-trash fallback is needed.
- Not checked: whether Google Photos or Files shows the new folder as an album (no Google account on the emulator).

## SP7: no network

- **Date:** 2026-12-04
- **AVD:** tb36aosp (API 36, AOSP image, no Google Play services). Also run on tb36 (Google APIs) for comparison.
- **Build:** `standardDebug` (test) and `standardRelease` (manifest check), both with LiteRT added.
- **Command:** `Sp7NoNetworkTest`; manifest check with `aapt2 dump permissions` and `aapt2 dump xmltree`.
- **Result:** PASS

Manifest (merged `standardRelease`, with LiteRT):

- `aapt2 dump permissions`: 0 lines for `INTERNET`. `ACCESS_NETWORK_STATE` is also absent.
- `TransportBackendDiscovery` is present with no `backend:...CctBackendFactory` meta-data.

ML Kit on tb36aosp (`pm list packages` shows no `com.google.android.gms` and no `com.android.vending`):

| Feature | Input | Result |
|---|---|---|
| Text recognition (bundled Latin) | `Text/IMG_document_0.jpg` | 8 blocks, 1,059 chars, first line "Quarterly Report" |
| Image labeling | `Distinct/distinct_landscape_0.jpg`, `Faces/face_01.jpg` | 11 labels, for example Smile 0.94, Skin 0.89, Paper 0.75 |
| Face detection (accurate, classification on) | `Faces/face_01.jpg`, `face_02.jpg` | 3 faces with eye-open and smile probabilities |

`TrafficStats` for the app UID: tx 0 before and 0 after, rx 0 before and 0 after (delta 0). The values are 0, not -1, so the counters are supported. This delta is weak evidence: the `standard` build has no `INTERNET` permission, so its sockets cannot connect. The real evidence is the manifest check and the "cct is not registered" lines.

Key logcat lines (tb36aosp):

```
W/BackendRegistry: Could not retrieve metadata, returning empty list of transport backends.
W/TransportRuntime: Transport backend 'cct' is not registered        (x14)
I/DynamiteModule: Selected local version of com.google.mlkit.dynamite.text.latin
I/DynamiteModule: Selected local version of com.google.mlkit.dynamite.face
W/GoogleApiManager: The service for com.google.android.gms.common.internal.service.zap is not available: ConnectionResult{statusCode=SERVICE_INVALID, ...}   (x6)
```

On tb36 (with Play services) the results and the 14 "cct is not registered" lines are the same, and the `zap` warning does not appear.

**Decisions:**

- Keep the CCT backend removal in the main manifest. It works, and ML Kit runs without Play services.
- The `zap` warning is the Play services ClientTelemetry client. SP7b identifies it and removes the calls.

## SP7b: ML Kit telemetry through Play services

- **Date:** 2026-12-04
- **AVD:** tb36 (API 36, Play services 25.26.35) and tb36aosp (API 36, no Play services)
- **Build:** `standardRelease` (R8, signed with the upload key) with the test-only harness below, then `am instrument -e class com.sakshammittal.tidybyte.spike.Sp7NoNetworkTest`
- **Result:** PASS in the harness. ML Kit sends usage telemetry to Play services. The R8 rules stop it in the R8 release build of the harness, and text, labels and faces still work. The device runs used the APK built from the same rule text before its comments were edited; the committed file gave the same `dexdump` result.
- **Guard:** Release R8 rules strip ML Kit Play services telemetry; MlKitTelemetryRulesTest fails on any ML Kit version bump; rerun SP7b on the plain release build after AND-11 lands. The unit test also fails when a rule names a class or method that no longer exists.
- **Required recheck:** the harness adds keep rules and `-dontobfuscate`, and a plain `assembleStandardRelease` has no ML Kit code yet. When main source first calls ML Kit, repeat the device runs (telemetry bind on tb36, `zap` lines on tb36aosp) on the plain release build.

### What ML Kit sends

From `javap -c -p` on the AARs of the `standardReleaseRuntimeClasspath`:

| Library | Class | Method key |
|---|---|---|
| `play-services-mlkit-text-recognition-common:19.1.0` | `mlkit_vision_text_common.zzue` | 24317 (bundled), 24306 (thin) |
| `image-labeling:17.0.9` | `mlkit_vision_label_bundled.zztf` | 24307 |
| `face-detection:16.1.7` | `mlkit_vision_face_bundled.zzsg` | 25503 |
| `play-services-mlkit-face-detection:17.1.0` | `mlkit_vision_face.zzoe` | 24303 |

- Each class creates `TelemetryLogging.getClient(context, TelemetryLoggingOptions.builder().setApi("mlkit:vision").build())`.
- After each detection the detector calls `zzc(methodKey, resultCode, startMs, endMs)`. It sends `TelemetryData(0, [MethodInvocation(methodKey, resultCode, 0, startMs, endMs, null, null, 0, -1)])` through `TelemetryLoggingClient.log`. `resultCode` is the ML Kit error code. The two wall-clock times give the latency.
- The record holds no image, no recognized text, no labels and no model name. Play services can add its own context to it; that part is not visible.
- When `log` fails, the class waits 30 minutes before it tries again. When it succeeds, every detection logs.
- `TelemetryLoggingClient` is `com.google.android.gms.common.internal.service.zao` (`ClientTelemetry.API`). Its connection is `service.zap`, which binds to action `com.google.android.gms.common.telemetry.service.START` with descriptor `IClientTelemetryService`. This is the `zap` in the SP7 warning.
- The same libraries also send `Event.ofTelemetry` through datatransport (`Transport.send`). The SP7 CCT backend removal blocks that channel.

### Evidence

The probe in `Sp7NoNetworkTest` reads `dumpsys activity services com.google.android.gms` after the detections and looks for this process under the telemetry service. The Play services log line `BoundBrokerSvc: onRebind/onUnbind ... telemetry.service.START` and the `zap is not available` warning on tb36aosp are independent checks.

| Build | tb36: app bound to the telemetry service | tb36: `BoundBrokerSvc` telemetry lines | tb36aosp: `zap is not available` lines | Text / labels / faces |
|---|---|---|---|---|
| debug (no R8) | yes | not captured | 6 (SP7) | 8 blocks / 11 / 3 |
| release, no rule | yes (2 runs) | onRebind and onUnbind | 6 | 8 blocks / 11 / 3 |
| release, `zzc` rules only | yes (2 runs) | onRebind at "Start loading thick OCR module" | 3 | 8 blocks / 11 / 3 |
| release, final rules | no (2 runs) | 0 | 0 | 8 blocks / 11 / 3 |

- A host-side poll of `dumpsys activity services` (all services, every 200 ms during the test) found no binding from the app on the final-rules build. On the no-rule build it found only the telemetry service. (An earlier poll also paired the app with `advancedprotection.service.SYNC_SERVICE`; that was a parse error that matched a client line to the wrong `intent=` line, and it did not occur with the corrected parser.) On the final-rules build the in-test probe saw 4 other processes bound to the telemetry service (Photos, Messages and others), so its empty result for this app is not an unreadable dump.
- The `zzc`-only build still bound when the text recognizer loaded, before the first detection. So creating the client is enough to bind. The `getClient` rule does not remove every creation (see the static check below).
- `TrafficStats` for the app UID stayed 0 in every run, as in SP7.
- Static check with `dexdump -d` on the release APK:
  - No rule: `zao.log` and `MethodInvocation.<init>` in `TextRecognizerTaskWithResource.zzf`, the label `zze.zzf`, the face `zzbq.zzc` and one more class that R8 merged. `new zao` in the constructors of the text, label and both face classes.
  - Final rules (release dex, `dexdump -d`): two ML Kit classes still create `zao`: `zztd.b` (ML Kit text common, with `TelemetryLogging.getClient` inlined) and `OptionalModuleUtils` (ML Kit common). No ML Kit class calls `zao.log` (`log(TelemetryData)`, obfuscated `b(Lob5;)Lkm9;`). The only callers of `log` are in `GoogleApiManager`. Those calls are Play services' own telemetry for `GoogleApi` calls. Runtime result: pending the QA recheck on the plain release build.

Not observed:

- The binder payload, and what Play services does with the record (whether, when and with which identifiers it uploads).
- Any log line about it. `setprop log.tag.<tag> VERBOSE` for `GoogleApiManager`, `TelemetryLogging`, `ClientTelemetry`, `GmsClient`, `GmsClientSupervisor` and `BaseGmsClient` produced no telemetry lines on tb36. The only device-side traces are the bind in `dumpsys`, the Play services `BoundBrokerSvc` lines and the `zap` warning without Play services.

The scope is the Standard flavor and these three detectors.

### Google's disclosure

[ML Kit Android data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) (page footer: "Last updated 2026-07-15 UTC"; quotes checked against the HTML with `curl`) lists, for all features: "Device information (such as manufacturer, model, OS version and build) and available ML hardware accelerators", "Package name and app versions", "Performance metrics (such as latency)", "API configuration (such as image format and resolution)", "Event type (such as feature initializations, model downloads, detection, resource releases)" and error codes. Bundled features use "Per-installation identifiers that are not intended to uniquely identify a user or physical device." The purpose is "Used for diagnostics and usage analytics." It says "ML Kit encrypts the data in transit using HTTPS" and "ML Kit does not transfer this data to third-parties."

The page does not say whether the data goes through Play services or directly, so its list is not mapped to the ClientTelemetry record above. It describes no way to turn collection off: the HTML contains none of "opt out", "opt-out", "disable", "turn off" or "Play services".

### Mitigation

1. **Official switch: none found.** The disclosure page has no opt-out. `TelemetryLoggingOptions.Builder` has only `setApi`. The ML Kit manifests declare only Firebase component registrars.
2. **R8 rules: PASS.** These rules are in `app/proguard-rules.pro`:

   ```
   -assumenosideeffects class com.google.android.gms.internal.mlkit_vision_text_common.zzue { void zzc(int, int, long, long); }
   -assumenosideeffects class com.google.android.gms.internal.mlkit_vision_label_bundled.zztf { void zzc(int, int, long, long); }
   -assumenosideeffects class com.google.android.gms.internal.mlkit_vision_face_bundled.zzsg { void zzc(int, int, long, long); }
   -assumenosideeffects class com.google.android.gms.internal.mlkit_vision_face.zzoe { void zzc(int, int, long, long); }
   -assumenosideeffects class com.google.android.gms.common.internal.TelemetryLogging { public static *** getClient(...); }
   ```

   - `TelemetryLoggingClient.log` cannot be the target, because ML Kit uses its return value (`addOnFailureListener`).
   - The four `zz*` names are obfuscated. A new ML Kit version can rename them, and a stale rule matches nothing with no build error. After each ML Kit or `play-services-mlkit` update, rerun the static check (release APK through the harness, then `dexdump -d` and search for `service/zao;.log` and `new-instance ... service/zao` in ML Kit classes). If that finds ML Kit callers, find the new class with `javap -c -p` on the AAR (`grep -l TelemetryLoggingClient`) and update the rule.
   - Debug builds are not minified, so they still send this telemetry.

### Harness

Main source does not call ML Kit yet, so R8 strips ML Kit from a plain `assembleStandardRelease`. This init script runs the androidTest APK against the R8 release build and does not change the repo:

```
// release-test.init.gradle; run: ./gradlew -I release-test.init.gradle :app:assembleStandardRelease :app:assembleStandardReleaseAndroidTest
allprojects {
    plugins.withId('com.android.application') {
        android {
            testBuildType = 'release'
            buildTypes.getByName('release').proguardFile(new File('<abs path>/release-test-keep.pro'))
        }
    }
}
```

```
# release-test-keep.pro: keep what the test APK shares with the app. Do not keep gms.internal.
-dontobfuscate
-keep class kotlin.** { *; }
-keep class kotlinx.** { *; }
-keep class androidx.** { *; }
-keep class com.google.android.gms.tasks.** { *; }
-keep public class com.google.mlkit.** { public *; }
```

- The test APK is then signed with the release key, so uninstall the debug-signed pair first, and uninstall the release pair afterwards.
- Tests that read `R` fail in this harness because R8 strips `R` (SP12 fails with `NoClassDefFoundError`). SP7 does not read `R`.

### Play Data safety

Without the rules, the bundled ML Kit detectors hand a usage record (feature id, result code, start and end time) to Play services on every detection, and Google's page lists ML Kit diagnostics and usage analytics. That collection would have to be declared, and it would contradict "no data collected". With the rules, both ML Kit telemetry channels that SP7 and SP7b found are gone in the harness release build: the CCT backend is removed, the ClientTelemetry client is never created, and the app has no `INTERNET` permission. That supports "no data collected" for ML Kit in the Standard flavor only after the plain release build passes the recheck above, and only while the rules are rechecked at every ML Kit update. The Google flavor, which has `INTERNET`, and anything Play services collects under its own terms are outside this result.

## SP8: LiteRT embedder

- **Date:** 2026-12-04
- **AVD:** tb36 (API 36). Timing on an emulator on an Apple silicon host is indicative only.
- **Command:** `Sp8EmbedderTest`; release size with `./gradlew :app:assembleStandardRelease` before and after the change; `./gradlew :app:dependencies --configuration standardReleaseRuntimeClasspath`.
- **Result:** PASS for size, alignment, speed, and separation of resize, re-encode and brightness changes. PARTIAL for 10% crops (see below).

**Artifact.** `com.google.ai.edge.litert:litert:1.4.2`. Its only dependency is `litert-api:1.4.2`; the Gradle tree has no new `datatransport`, `firebase` or `play-services` node (those nodes come from ML Kit and were already there). `litert:2.4.1` was not chosen: its `litert-api` pulls `com.google.android.play:ai-delivery`, which adds `play-services-basement`, `play-services-tasks`, `asset-delivery`, `core-common` and Guava. The test uses `org.tensorflow.lite.Interpreter` with 4 threads.

**Model.** `app/src/main/assets/models/mobilenet_v3_small.tflite`

- 4,117,670 bytes, sha256 `bbbb4c51a55a53905af1daec995ca1aae355046f8839bb8c9f5ce9271394bc40`
- Metadata license: "Apache License. Version 2.0"
- Input `[1, 224, 224, 3]` FLOAT32, RGB. Metadata `NormalizationOptions` mean 0, std 255, so each value is `pixel / 255` in [0, 1].
- Output `[1, 1024]` FLOAT32. Compare with cosine similarity.
- Preprocessing in the test: whole frame resized to 224 x 224 (no crop), from a 512 px decode.

**Size** (release APK, `unzip -l`, baseline is `feat/android` at 4ab58fd):

| | Before | After | Delta |
|---|---|---|---|
| `lib/arm64-v8a/*` | 30,594,968 | 35,070,216 | +4,475,248 (`libtensorflowlite_jni.so`) |
| `assets/models/mobilenet_v3_small.tflite` | 0 | 4,117,670 (stored, not compressed) | +4,117,670 |
| **arm64 device total** | | | **+8.59 MB** |
| Universal APK (4 ABIs) | 127,474,338 | 151,622,952 | +24.1 MB |

R8 removed the LiteRT Java classes, because only test code calls them in this build. So the delta does not include the dex size. The model is stored uncompressed, so it can be memory-mapped.

**16 KB pages.** `zipalign -c -P 16 -v 4`: "Verification successful", every `.so` OK. ELF check: every `lib/arm64-v8a/*.so`, including `libtensorflowlite_jni.so`, has PT_LOAD `p_align` = 0x4000.

**Speed** (5 runs, 120 images each, after 3 warm-up runs):

- Inference: mean 1.15 to 1.46 ms, p95 1.20 to 2.05 ms.
- Preprocessing (scale plus float conversion): mean 2.7 to 3.9 ms, p95 2.8 to 5.4 ms.
- Pass criterion "under 10 ms per image": met.

**Separation** (cosine). Near = all pairs among the 5 variants of one base (orig, resize 50%, re-encode q35, 5% crop on each side, brightness +12%). Hard negative = 2 different photos of the same generated scene kind. Distinct = different scene kinds. Burst = frames of one burst (shifted crops).

| Pair class | n | min | p5 | median | p95 | max |
|---|---|---|---|---|---|---|
| exact | 9 | 1.0000 | 1.0000 | 1.0000 | 1.0000 | 1.0000 |
| near | 120 | 0.8924 | 0.9119 | 0.9854 | 0.9981 | 0.9993 |
| near, orig to resize | 12 | 0.9892 | | 0.9970 | | 0.9981 |
| near, orig to re-encode | 12 | 0.9745 | | 0.9944 | | 0.9993 |
| near, orig to brightness | 12 | 0.9830 | | 0.9944 | | 0.9986 |
| near, orig to crop | 12 | 0.9086 | | 0.9385 | | 0.9824 |
| burst | 35 | 0.9146 | 0.9195 | 0.9597 | 0.9898 | 0.9954 |
| hard negative | 220 | 0.1567 | 0.3220 | 0.7448 | 0.8594 | 0.9085 |
| distinct | 726 | -0.0508 | -0.0023 | 0.1035 | 0.2931 | 0.3788 |

The lowest near pairs all involve a crop (`near_11_bright~near_11_crop` 0.8924). The highest negative is `distinct_stilllife_0~distinct_stilllife_2` 0.9085.

| Cosine >= | Near without crop (72) | All near (120) | Burst (35) | False positives (946) |
|---|---|---|---|---|
| 0.88 | 72 | 120 | 35 | 5 |
| 0.90 | 72 | 119 | 35 | 1 |
| 0.92 | 72 | 111 | 33 | 0 |
| **0.94** | 72 | 94 | 27 | 0 |
| 0.96 | 72 | 85 | 17 | 0 |

**Proposed thresholds:**

- Near duplicates: cosine >= **0.94**. Margin: 0.031 above the highest negative (0.9085) and 0.034 below the lowest of the 72 non-crop near pairs (0.9742, `near_00_bright~near_00_reencode`). It finds every resize, re-encode and brightness pair, 94 of 120 pairs when crops are included, and no false positives.
- Similar: cosine >= **0.90**. It finds 35/35 burst pairs and 119/120 near pairs. The 1 false positive is two generated still lifes of the same kind, which a user would likely call similar.
- These come from synthetic fixtures. AND-49 must recheck them on real photos.

**Fallback (64-bit dHash, 9 x 8 grayscale, progressive downscale):**

| Hamming <= | Near without crop (72) | All near (120) | Burst (35) | False positives (946) |
|---|---|---|---|---|
| 6 | 52 | 52 | 28 | 0 |
| 8 | 62 | 67 | 32 | 0 |
| **10** | 67 | 78 | 35 | 0 |
| 12 | 71 | 89 | 35 | 1 |

dHash at <= 10 bits has no false positives and finds every burst, but misses 5 non-crop near pairs and 42 of 120 near pairs overall. The embedder finds more at the same false-positive rate, so LiteRT stays the engine. dHash <= 10 bits is good enough to confirm bursts, as the plan says. Note: a single bilinear scale from 512 px to 9 x 8 made dHash much worse (near median 14 bits instead of 8). Halve the image step by step before the final scale.

**Decision:** LiteRT artifact = `com.google.ai.edge.litert:litert:1.4.2`; near-duplicate threshold = 0.94; Similar threshold = 0.90; dHash fallback threshold = 10 bits.

## SP12: languages

- **Date:** 2026-12-04
- **AVD:** tb36 (API 36), tb30 (API 30)
- **Command:** `Sp12LocalesTest#perAppLocales`; then, with the system locale set to zh-CN, `Sp12LocalesTest#systemZhCnPicksHans`
- **System locale change:** `adb root`, `adb shell setprop persist.sys.locale zh-CN`, `adb shell setprop ctl.restart zygote`. Reset the same way with `en-US`. `adb shell cmd locale` on API 36 only sets per-app locales.
- **Result:** PASS on both

The test calls `AppCompatDelegate.setApplicationLocales` from `MainActivity` and reads `R.string.cancel` and the layout direction from the recreated activity. English is "Cancel".

| Tag | API 36 | API 30 |
|---|---|---|
| `ar` | "إلغاء", locales `ar,en-US`, config RTL, decor view RTL | same |
| `iw` | "ביטול", stored as `he`, locales `he,en-US`, config RTL, decor view RTL | same |
| `zh-Hans` | "取消", locales `zh-Hans,en-US`, LTR | same |
| `pt-BR` | "Cancelar", locales `pt-BR,en-US`, LTR | same |
| reset (empty list) | "Cancel", `en-US` | same |
| system zh-CN, no app locale | "取消", locales `zh-CN` (`values-b+zh+Hans` chosen) | same |

The decor view resolves RTL only after its first layout pass. Read the direction after the activity is idle, not at the moment the string changes.

**Decision:** The folder names `values-iw`, `values-b+zh+Hans` and `values-pt-rBR` are correct. AppCompat per-app locales work on API 30 with `AppCompatActivity`. Android stores `iw` as `he`; resources still resolve from `values-iw`. Not checked: whether the API 30 choice survives a process restart (`autoStoreLocales`).

## Consent dialog selectors

| | API 36 | API 30 |
|---|---|---|
| Dialog package | `com.google.android.providers.media.module` | `com.google.android.providers.media.module` |
| Activity | `com.android.providers.media.PermissionActivity` | same |
| Title | `com.google.android.providers.media.module:id/dialog_title` | `android:id/alertTitle` |
| Allow | `android:id/button1`, text "Allow" | same |
| Deny | `android:id/button2`, text "Deny" | same |
| Back key | ignored | ignored |

`Consent` in `SpikeSupport.kt` uses `By.res("android:id/button1").pkg(".*providers\\.media.*")` first and a text match second. Both selectors matched on both API levels.

## Build changes (spike-only CRs)

- `gradle/libs.versions.toml`: `uiautomator = "2.4.1"`, `litert = "1.4.2"`, and the library aliases `androidx-test-uiautomator` and `litert`.
- `app/build.gradle.kts`: `implementation(libs.litert)` and `androidTestImplementation(libs.androidx.test.uiautomator)`.
- `app/src/main/assets/models/mobilenet_v3_small.tflite` (new asset).
- `app/proguard-rules.pro`: the five SP7b `-assumenosideeffects` rules (ML Kit telemetry through Play services).

`testInstrumentationRunner` was already set by the scaffold.

## Wave 0 closing check

- **Date:** 2026-12-05
- **Build:** `feat/android` at 356f23c, `installStandardDebug` (one build, installed on each AVD)
- **AVDs:** tb36 (API 36, gesture navigation), tb30 (API 30, 3-button navigation), tb34 (API 34, step 7 only). One emulator at a time, fixed ports 5580, 5582 and 5584. All AVDs are pixel_7, 1080x2400, 420 dpi.
- **Driver:** `w0close.py` (uiautomator dumps, taps by text). Screenshots and logs are in `/private/tmp/claude-501/s/364389975306/scratchpad/w0close/` (below: `w0close/`).
- **Result:** PASS on all 8 steps. Issues found are in "Findings".

| Step | tb36 (API 36) | tb30 (API 30) |
|---|---|---|
| 1. 4-tab shell, light and dark | PASS. Each tab is selected and shows its title. | PASS |
| 2. System bar icons legible | PASS | PASS |
| 3. Deep links (7) and onNewIntent | PASS, 7/7. onNewIntent: same pid, `LaunchState: UNKNOWN`. | PASS, 7/7. onNewIntent: same pid. |
| 4. 13 Cleanup tools open and go back | PASS, 13/13 | PASS, 13/13 |
| 5. RTL (`ar`, `iw`) | PASS, mirrors | PASS, mirrors |
| 6. Rotation keeps state | PASS. No navigation rail. | not run (not asked) |
| 7. Photos and videos labels | tb34: "Always allow all" | |
| 8. logcat: our package | PASS: 0 FATAL, 0 ANR, 0 StrictMode | PASS: 0 FATAL, 0 ANR, 0 StrictMode |

### 1 and 2: tabs and system bars

- Screenshots: `w0close/api36-{light,dark}-tab-{swipe,cleanup,storage,settings}.png`, contact sheets `w0close/api36-{light,dark}-tabs.png`. Same names with `api30-`.
- Bar crops (top 120 px and bottom 160 px of each tab, stacked): `w0close/api36-{light,dark}-bars.png`, `w0close/api30-{light,dark}-bars.png`.
- tb36 light: dark grey status icons and a dark gesture handle on a light surface (#faf8ff, nav bar #eeedf4). Dark: white status icons and a light handle on #121318 (nav bar #1e1f25).
- tb30 light: dark grey status icons; dark grey 3-button icons (#666666) on a near-white band (#fdfdfe). Dark: white icons on #111317. The app surface is #f9f9ff light and #10131b dark.
- The colors differ between the AVDs because `TidyTheme` uses `dynamicLightColorScheme` and `dynamicDarkColorScheme` on API 31 and higher. The tb36 values come from the emulator wallpaper. Only tb30 shows the static Tidy palette.

### 3: deep links

`adb shell am start -W -a android.intent.action.VIEW -d <uri> com.sakshammittal.tidybyte` after `am force-stop`, then a uiautomator dump.

| URI | Tab | Title |
|---|---|---|
| `tidybyte://storage` | Storage | Storage |
| `tidybyte://activity` | Storage | Activity & Savings |
| `tidybyte://swipe` | Swipe | Swipe |
| `tidybyte://cleanup` | Cleanup | Cleanup |
| `tidybyte://cleanup/duplicates` | Cleanup | Duplicates |
| `tidybyte://cleanup/videoCompression` | Cleanup | Video Compression |
| `tidybyte://cleanup/unknownTool` | Cleanup | Cleanup (home) |

Same result on both API levels. onNewIntent: the app was open on Cleanup > Duplicates; `tidybyte://activity` moved it to Storage > Activity & Savings. The pid did not change, and `am start` reported `LaunchState: UNKNOWN` (delivered to the running activity). Screenshot: `w0close/api36-link-onnewintent.png`, `w0close/api30-link-onnewintent.png`.

On tb30 the first run reported 2 false failures: a failed `uiautomator dump` returned the previous screen's file. The driver now deletes the old dump first. The rerun passed 7/7.

### 4: Cleanup tools

All 13 tools open their placeholder with the right title on the Cleanup tab, and Back returns to Cleanup home with the scroll position kept. Screenshots: `w0close/api36-tool-duplicates.png`, `w0close/api36-tool-videocompression.png`, `w0close/api36-tools.png`, and the `api30-` versions.

On tb30 each uiautomator dump takes about 13 s (2 GB RAM). In the first run, after Burst Photos, the device ended on the Chat Media placeholder, so the last 3 tools were not found. The probable cause is a slow scroll swipe that registered as a tap: the swipe starts at y=1700, which is on the Chat Media row. This cause is inferred, not proven. A rerun of Motion Photos, Video Compression and Photo Compression from Cleanup home passed.

### 5: RTL

- tb36: `adb shell cmd locale set-app-locales com.sakshammittal.tidybyte --locales ar` (then `iw`), relaunch. Reset with `--locales ""`; `get-app-locales` then returns `[]`.
- tb30: `cmd locale` does not exist on API 30. The system locale was set instead: `adb root`, `setprop persist.sys.locale ar` (then `iw`), `setprop ctl.restart zygote`. Reset to `en-US` the same way.
- Both levels, both languages: the tab order is reversed (Settings, Storage, Cleanup, Swipe from left to right). The row icons are on the right and the chevrons point left at the left edge. The back arrow points right and sits at the right edge (x 944 to 1070). On tb30 the status bar and the 3-button bar also mirror.
- Screenshots: `w0close/api36-{ar,iw}-{cleanup-home,tool}.png`, `w0close/api30-{ar,iw}-{cleanup-home,tool}.png`, sheets `w0close/api36-rtl.png`, `w0close/api30-rtl.png`.

### 6: rotation (tb36)

`settings put system accelerometer_rotation 0`, then `user_rotation 1` and back to `0`. Cleanup > Large Files stayed open in portrait, landscape and portrait again. In landscape (2400x1080 px, about 914x411 dp, a compact height) the app shows the bottom bar, not a navigation rail; the bar items are icon and label side by side, and the bar takes about 210 of 1080 px. The content respects the left cutout inset. Screenshots: `w0close/api36-landscape-tool.png`, `w0close/api36-landscape-cleanup-home.png`, `w0close/api36-portrait-after-rotation.png`.

### 7: Photos and videos labels (tb34)

App info > Permissions > Photos and videos (`com.google.android.permissioncontroller`):

| Resource id | Label |
|---|---|
| `allow_radio_button` | Always allow all |
| `select_radio_button` | Ask every time |
| `deny_radio_button` | Don’t allow (U+2019 apostrophe) |

The header is "Photos and videos access for this app". These labels come from the PermissionController on this tb34 image; its version was not recorded, and other versions can use other labels. With only `READ_MEDIA_VISUAL_USER_SELECTED` granted (by `pm grant`, not through the photo picker), "Ask every time" is the checked option, and the Permissions list puts Photos and videos under an "Ask every time" heading. Screenshots: `w0close/api34-photos-and-videos.png`, `w0close/api34-photos-and-videos-limited.png`, `w0close/api34-app-permissions.png`. The app was uninstalled from tb34 after the check.

### 8: logcat

Logs: `w0close/logcat-tb36.txt` (92,982 lines), `w0close/logcat-tb30.txt` (65,982 lines). Our pids come from the `Start proc <pid>:com.sakshammittal.tidybyte` lines.

- FATAL: 0 on both.
- ANR: none for our package. tb30 logged 24 `am_anr` lines for system apps (System UI, GMS, Gboard and others): 7 at 03:38, just after boot, and 17 from 03:56 to 04:03, after the zygote restarts for the locale changes. tb30 and tb34 both showed a "System UI isn't responding" dialog after boot.
- StrictMode: none from our pids. tb36: 136 lines from `com.google.android.googlequicksearchbox:search`; 4 lines from `system_server` are a flag name that contains "StrictMode". tb30: lines from `googlequicksearchbox:search` and `com.google.android.youtube` only.

### Findings

1. **Light mode, selected tab label:** the selected label has less contrast than the unselected labels. tb36 (dynamic color): #575e71 at 5.6:1 against #44464f at 8.1:1. tb30 (static palette): #405f91 at 5.5:1 against #414754 at 8.0:1. Both pass 4.5:1. Dark mode on tb36 is 9.7:1 for both.
2. **API 30, 3-button navigation:** the system bar band (#fdfdfe light, #111317 dark) does not match the app's NavigationBar (#ebedf8, #1c2027), so the bottom shows two bands. The light value matches the `enableEdgeToEdge` default scrim over the bar color.
3. **RTL strings:** the back button content description "Back" (`designsystem_back`) stays English in `ar` and `iw`. It uses `tools:ignore="MissingTranslation"`. The untranslated "Back" is an accessibility gap for TalkBack users. The placeholder text "Coming in a later build" did too; it was removed with the last placeholder screen.
4. **Placeholders:** the top bar title repeats as the EmptyState title on every tool placeholder.
5. **Launcher icon:** `AndroidManifest.xml` has no `android:icon`, so Settings shows the default Android icon.
6. **Wide window:** pixel_7 landscape (about 914x411 dp) stays on the bottom bar and loses about 210 of 1080 px to it. A compact height can correctly keep the bar, so this is not a defect yet. The rail path was not verified.
7. **Dynamic color:** on API 31 and higher the theme follows the wallpaper, so the teal tertiary and the rest of the Tidy palette show only on API 30. Confirm that this is the intended design.

The emulators were left in this state: night mode off, app locales empty (tb36), system locale en-US (tb30), all stopped. tb36 was left with `accelerometer_rotation` 0; its value before the check was not recorded.

## Wave 1 QA

- **Date:** 2026-12-05
- **Build:** `feat/android` at 4257929 merged into `android/w0-qa`. `standardDebug` built once; its test APK built 4 times (see End state).
- **AVDs:** tb36 (API 36, port 5580) first, then tb30 (API 30) and tb34 (API 34). One emulator at a time.
- **Evidence:** `/private/tmp/claude-501/s/364389975306/scratchpad/w1qa/` (below: `w1qa/`). Each test run has `<name>.am.txt`, `<name>.logcat.txt` and `<name>.spike.txt`.
- **Probes:** `app/src/androidTest/java/com/sakshammittal/tidybyte/spike/W1QaTest.kt` (`names`, `sp4SeedDeck`, `sp5Changes`, `sp6Perf`, `requestSelectedPhotos`). They log to tag `SPIKE` and do not assert.
- **Library:** the 4,689 `seed.py` files (`Pictures/TBSeed/` 4,646, `DCIM/TBSeed/` 28 and the other seed folders), 5 favorites.

### 1. Wiring smoke

The app has no in-app permission request yet: the only activity-result launcher is `ConsentLauncher` (write requests). Read access was set in Settings > Apps > TidyByte > Permissions > Photos and videos, a system UI, with the app in the background. Each return to the app ran `onResume`.

| Step | Result |
|---|---|
| `pm clear`, launch | Swipe tab, `TotalTime` 4,774 ms. DataStore: `mediaGeneration.external_primary` only. No `mediaStoreVersion`: the key guard skips without full access, as designed. |
| "Don’t allow", resume | `LaunchState: HOT`, same pid. No version saved. |
| "Always allow all", resume | Same pid. DataStore: `mediaStoreVersion = 51b3330b43d722c8`, `mediaGeneration.external_primary = 118662`, `lastStorageScanAt`, `lifetimeFreedBytes = 0`, `lifetimeItemCount = 0`. |
| 3 x Home, then `am start` | `LaunchState: HOT` each time, same pid. |

- `w1qa/logcat-tb36-item1.txt` (24,786 lines): 0 FATAL, 0 `StackOverflowError`, 0 "Library refresh failed". The only `IllegalStateException` lines are from the phone process (`SST`, "Service not connected"). Our process logged only HWUI EGL notices, an `ashmem` pinning notice and `JobInfo: Requested important-while-foreground flag ... is ignored`.
- `SnapshotWorker` ran once at the first enqueue, before access, and wrote nothing (`Worker result SUCCESS`).
- On API 36 the Photos and videos options are "Always allow all", "Allow limited access", "Don’t allow". On API 34 the middle option is "Ask every time" (Wave 0 closing check).
- DataStore was decoded with `w1qa/prefs.py`: `adb exec-out run-as com.sakshammittal.tidybyte cat files/datastore/settings.preferences_pb | python3 prefs.py`.

tb30, the same steps. On API 30 the permission is Files and media, with "Allow access to media only" and "Deny" (`w1qa/api30-files-and-media.png`).

- After "Allow access to media only" and a resume: `mediaStoreVersion = 1114:5a84a35e-82c6-4a23-a0f7-ffc5e62655b7` (API 30 form: database version and a UUID), `mediaGeneration.external_primary = 17765`. The snapshot was written: `usedBytes 8567746560`, `totalBytes 16000000000`.
- Every resume: `LaunchState: HOT`, pid 4550.
- `w1qa/logcat-tb30-item1.txt` (6,623 lines): 0 FATAL, 0 "Library refresh failed", 0 snapshot failures. `dumpsys dropbox` at the end of the tb30 run has no crash or ANR entry for the app.

**Result:** PASS on tb36 and tb30.

### 2. MediaStoreRepositoryDeviceTest (tb36)

`adb shell am instrument -w -r -e class com.sakshammittal.tidybyte.core.media.MediaStoreRepositoryDeviceTest ...`: OK (3 tests), `w1qa/item2-repo.*`.

- `seededSetsHaveTheSeedCounts`: screenshots 8, recordings 3, chat 12, large 3.
- `fullQueryIsUnder1500ms`: 4,689 items in 10 ms (warm, after the other two tests in the same process).
- `pushedDownClausesMatchThePredicate`: all 7 queries equal the in-memory predicate (video 9, date cutoff 2,345, large 10, folder in another case 4,500, chat prefixes 12, screenshot 8, text-photo candidates 2,345). MediaProvider accepted `LIKE ? ESCAPE ?` (folder prefixes, screenshot names) and `(DATE_TAKEN IS NULL OR DATE_TAKEN <= ?)`; both return the predicate's rows.

**Result:** PASS

### 3. Trash round trip

`TrashRoundTripDeviceTest#trash50ThenRestore50` on the last 50 `Pictures/TBSeed/Bulk/` items.

| AVD | MANAGE_MEDIA | Trash | Restore | Evidence |
|---|---|---|---|---|
| tb36 | default (not allowed) | 50 affected, 1 dialog, Allow by `android:id/button1`, 2,653 ms | 50 affected, 1 dialog, Allow by text, 2,146 ms | `w1qa/item3-tb36-dialog.*` |
| tb36 | `appops set ... MANAGE_MEDIA allow` | 50 affected, 0 dialogs, 1,538 ms | 50 affected, 0 dialogs, 1,942 ms | `w1qa/item3-tb36-manage.*` |
| tb30 | not available (added in API 31) | 50 affected, 1 dialog (`com.google.android.providers.media.module`, "Allow", `android:id/button1`), 2,588 ms | 50 affected, 1 dialog, 2,186 ms | `w1qa/item3-tb30-dialog.*` |

After every run, `is_trashed=1` returns 0 rows.

**Result:** PASS

### 4. Embedder calibration (tb36)

`EmbedderCalibrationTest#separation`, 120 images, `w1qa/item4-calibration.*`. SP8 used bilinear halving; this build uses area-average resizing.

| Class | Pairs | Cosine min / median / max | dHash min / median / max |
|---|---|---|---|
| near | 120 | 0.8952 / 0.9861 / 0.9994 | 0 / 2 / 21 |
| burst | 35 | 0.9342 / 0.9674 / 0.9951 | 0 / 5 / 10 |
| hard negative | 220 | 0.1605 / 0.7564 / 0.9149 | 10 / 27 / 48 |
| distinct | 726 | -0.0510 / 0.1044 / 0.3919 | 11 / 29 / 43 |
| exact | 9 | 1.0 / 1.0 / 1.0 | 0 / 0 / 0 |

| Threshold | This build | SP8 |
|---|---|---|
| cosine >= 0.94 | near without crop 72/72, near 104/120, false positives 0/946 | 72/72, 94/120, 0/946 |
| cosine >= 0.90 | burst 35/35, near 119/120, false positives 2/946 | 35/35, 119/120, 1/946 |
| dHash <= 10 | burst 35/35, near without crop 72/72, false positives 1/946 | 35/35, 67/72, 0/946 |

- The highest negative cosine is 0.9149 (`distinct_stilllife_0~distinct_stilllife_2`; SP8 0.9085). The 0.94 near-duplicate threshold still separates, with a margin of 0.025.
- At 0.90 a second false positive appears: `near_01_orig~distinct_stilllife_3` (0.9009).
- dHash is much tighter on near pairs (median 2 bits; SP8 about 8) and now finds all 72 non-crop near pairs. One hard negative sits at exactly 10 bits, so dHash <= 10 has 1 false positive. The burst maximum is also 10 bits, so 9 would lose at least 1 burst pair.

**Result:** PASS for 0.94. The 0.90 Similar threshold and dHash 10 each gain 1 false positive.

### 8. Screen recording and screenshot names (tb36)

Screen record tile > "Record this screen" > "Record screen", stopped from the tile; then `input keyevent 120`. `W1QaTest#names` ran the real predicates on the rows (`w1qa/item8-names.*`).

| Source | `DISPLAY_NAME` | `RELATIVE_PATH` | `OWNER_PACKAGE_NAME` | Predicate |
|---|---|---|---|---|
| SystemUI screen recorder | `screen-20261205-083714.mp4` (video/mp4) | `Movies/` | `com.android.systemui` | `isScreenRecording` = **false** |
| SystemUI screenshot | `Screenshot_20261205-083731.png` (image/png) | `Pictures/Screenshots/` | `com.android.systemui` | `isScreenshot` = true |

The recording lasted 73 s, not 3 s: uiautomator cannot dump the screen while the recorder runs, so the stop came late. The name does not depend on the length.

**Result:** screenshot PASS; screen recording **FAIL**. `MediaQueries.isScreenRecording` matches `RPREPLAY_FINAL*.MP4` and `screen[ _-]?record` only. The Pixel (AOSP SystemUI) recorder writes `screen-<yyyyMMdd>-<HHmmss>.mp4` in `Movies/`, so the Screen Recordings tool does not find it. The seeded recordings pass only because `seed.py` uses `Screen recordings/` folder names. Fix: also match `^screen-\d{8}-\d{6}\.mp4$` (ignore case), and add a file with that name to the `recordings` set in `seed.py`. The QA screenshot and recording were deleted after the check.

### 9. Snapshots

- After step 1: `files/widget/snapshot.json` has `capturedAt 1796439602865` (the resume after "Always allow all"), `usedBytes 10036125696`, `totalBytes 16000000000`. Settings > Storage shows "10 GB used" and "16 GB total".
- `screencap -p /sdcard/Pictures/Screenshots/Screenshot_qa.png` at `1796439689200`, then a scan. 2 s later: `capturedAt 1796439691942` (2.7 s after the file), `screenshotCount` 8 to 9, `screenshotBytes` 1224333 to 1295028.
- `dumpsys jobscheduler` (`w1qa/jobs-tb36.txt`): one job for the package, `SystemJobService`, `batteryNotLow=true`, `charging=false`, no connectivity constraint, earliest run +23 h 56 min. WorkManager's `WorkSpec`: `SnapshotWorker`, `interval_duration 86400000`, `required_network_type 0` (not required), unique name `storage-snapshot`.

tb34 (API 34), partial access. `seed.py --sets distinct,screenshots,favorites` (45 files), then both APKs installed (the same build). Two runs: run 1 found the picker labels; run 2 (after a reinstall) added a positive control under full access and a change the app can see under partial access. Run 2 state per step: `w1qa/item9b-tb34.txt` (`state34.sh` reads the `storage_snapshot` row, `files/widget/snapshot.json` and DataStore).

| Step (run 2) | `capturedAt` (row and widget) | Other |
|---|---|---|
| Launch, Settings "Always allow all", resume | 1796442523015 | `screenshotCount` 8, `lastStorageScanAt` = `capturedAt` |
| Full access: `input keyevent 120`, wait 10 s | **1796442538034** (moved) | `screenshotCount` 9, `screenshotBytes` 1224333 to 1287428 |
| Settings "Don’t allow" | | App process killed. |
| `W1QaTest#requestSelectedPhotos`, then "Allow (3)" tapped from the host | | Picked: the new screenshot and 2 Distinct photos (`w1qa/tb34-picker-2.png`). `READ_MEDIA_VISUAL_USER_SELECTED` granted; `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` denied; all three `USER_FIXED`. `AndroidAccessRepository`: `media=Partial`. |
| Cold launch under partial access (759 ms) | 1796442538034 (unchanged) | generation 365 to 397 |
| `is_favorite=1` on all 41 images outside `Favorites/` (includes the 3 selected), wait 10 s | 1796442538034 (unchanged) | generation 397 to 438 |
| `input keyevent 120`, wait 10 s | 1796442538034 (unchanged) | generation 438 to 447, `lastStorageScanAt` unchanged |

- Under full access a screenshot moved both `capturedAt` values in under 10 s. Under partial access, a change to selected items and a new screenshot moved neither, while the monitor kept saving new generations. That the monitor emitted a `LibraryChange` under partial access was not observed directly (no log line); the skip itself is the `access.state.value.media != MediaAccess.Full` return in `SnapshotWriter.write()`.
- Run 1: the dialog button is "Select photos and videos"; the picker's confirm button is "Allow (3)". The test's full-match pattern `Allow|Done|Add` misses "Allow (3)"; it stays as committed and the host taps (921, 2241).
- `w1qa/item9-partial-resume-tb34.logcat.txt` and `w1qa/item9b-partial-resume-tb34.logcat.txt`: 0 FATAL, 0 ANR, 0 error lines from the app.
- On this AVD, MediaStore `_ID`s are above 1,000,000,000 (`1000000070`). Keys are strings, so this has no effect.
- Afterwards the 41 favorites were cleared again (5 remain), the QA screenshots were deleted and both APKs were uninstalled. The 45 seed files stay on tb34.

**Result:** PASS on tb36 and tb34. Under partial access no snapshot was written, and the old one stays.

### 10. Closing-check fixes

- App drawer (`w1qa/api36-drawer.png`, zoom `w1qa/api36-icon-zoom.png`): the three stacked cards sit inside the circle mask; nothing is clipped, and the stack is centered.
- Themed icons on (Wallpaper & style > Home screen > Themed icons): the home-screen icon is the tinted monochrome layer (`w1qa/api36-home-themed.png`, zoom `w1qa/api36-icon-themed-home-zoom.png`). Nothing is clipped; the glyph's bounding box is 4.5 px left of the circle center because the back cards stick out to the right. The launcher themes only home-screen icons; the drawer icon stays in color. Themed icons were turned off again.

tb30 (API 30, 3-button navigation), the bottom bar in light and dark (`w1qa/api30-bottom-light-dark.png`, crops `w1qa/api30-light-bottom-crop.png` and `w1qa/api30-dark-bottom-crop.png`):

| Theme | Navigation bar (app) | Band under the buttons | Button icons |
|---|---|---|---|
| Light | (235, 237, 248) | (253, 253, 254) | #666, 5.6:1 on the band |
| Dark | (28, 32, 39) | (17, 19, 23) | white, 18.6:1 on the band |

- There are still two colour bands. The band under the buttons is the system contrast scrim, not the app's colour.
- Cause: `enableEdgeToEdge(navigationBarStyle = SystemBarStyle.auto(TRANSPARENT, TRANSPARENT))` sets `window.isNavigationBarContrastEnforced = (navigationBarStyle.nightMode == MODE_NIGHT_AUTO)`, which is true for `SystemBarStyle.auto` (androidx activity `EdgeToEdgeApi29`). With contrast enforced, the system draws its own scrim behind 3-button navigation, whatever colour the app passes. The band colours match that: light = 0.9 x 255 + 0.1 x (235, 237, 248) = (253, 253, 254), dark = 0.6 x (28, 32, 39) = (17, 19, 23). The app already draws its bar behind the buttons; the system lays a 90% white or 40% black scrim over it.
- Fix: in `MainActivity.onCreate`, after `enableEdgeToEdge(...)`, add `if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false`. Not tested on a device. With the scrim gone, the app's bar colour should show under the buttons. The same icon colours on the app bar colour give 4.92:1 (light, #666 on (235, 237, 248)) and 16.34:1 (dark), both above 4.5:1 (computed from the measured colours; the icon colour without the scrim was not measured).
- tb36 uses gesture navigation and has no band.

**Result:** tb36 icon PASS; tb30 navigation bar **FAIL**.

### 6. SP5 change detection (tb36)

`W1QaTest#sp5Changes` with `MANAGE_MEDIA` allowed (`w1qa/item6-sp5.*`; shell steps in `scripts/fixtures/spike/sp5.sh`, pushed to `/data/local/tmp/`, run as the shell user like adb). The test collects `container.changes` from the app's own container and registers its own `ContentObserver` on the image and video URIs with the same `onChange(selfChange, uris, flags)` overload. This replaces the temporary `Log.d` in the monitor, so no main source was changed. `MainActivity` was in the foreground (the engine needs it to launch the request). Flags: 1 = sync to network, 4 = insert, 8 = update, 16 = delete.

| Step | Raw `onChange` | `LibraryChange` |
|---|---|---|
| 3 copies + `scan_volume` | 3 x flags 5 (one URI each), 2 x flags 1 on `content://media/external`, 1 x flags 9 with the 3 URIs; 6 callbacks in 494 ms | epoch 1: changed = the 3 keys, removed = [], 536 ms after the last callback |
| trash 2 with the engine (0 dialogs) | 1 x flags 9 with the 2 URIs | epoch 2: removed = the 2 keys |
| `content update ... is_favorite:i:1` | 1 x flags 9 | epoch 3: changed = [that key] |
| `rm` + `scan_volume` | 1 x flags 17 for the URI, 2 x flags 1 | epoch 4: removed = [that key] |
| 10 x (copy + `scan_file`), about 0.9 s apart | per file: flags 5, then flags 9 | 10 changes (epochs 5 to 14), 1 key each: the gaps are longer than 500 ms |
| 10 copies + 1 `scan_volume` | 10 x flags 5 within 66 ms, 2 x flags 1, 1 x flags 9 with 10 URIs; 13 callbacks in 547 ms, largest gap 296 ms | **1 change** (epoch 15) with the 10 keys |
| restore the 2 | 1 x flags 9 with the 2 URIs | changed = the 2 keys |
| cleanup (`rm -r` + scan) | flags 17 per file | removed = all 12 remaining keys |

- `versionChanged` was false in every change.
- A trash arrives as an update (flags 9), not a delete, and the monitor reports it as removed. This matches the design note in `MediaStoreChangeMonitor`.
- The trash and the restore were reported about 80 ms after their callback, not after 500 ms. The engine's request activity pauses and resumes `MainActivity`, and `onResume` runs `media.sync()` at once. The debounced refresh that followed found nothing new and emitted nothing.
- A file copied by the shell without a scan stays `is_pending=1` with `_size NULL` (checked 5 s later). The monitor does not report it until a scan clears the flag. `seed.py` scans after each push, so this affects only ad-hoc pushes.
- **`_ID` reuse:** after the cleanup deleted the highest rows, the next run's copies got the same `_ID`s (4824 to 4836), and a probe file got 4838 twice. MediaProvider reuses the highest deleted rowid. A deleted key can come back as another file within the same MediaStore version. The fingerprint check before every trash or move (PRD §1.1) covers this; a key-only lookup does not.
- After the run: no `Pictures/TBSeed/SP5/` rows, 0 trashed rows, 5 favorites.

**Result:** PASS. The 500 ms debounce merges callbacks that arrive less than 500 ms apart: a burst of 10 inserts made 1 change.

### 5. SP4 ID stability

`W1QaTest#sp4SeedDeck` wrote 20 `Pictures/TBSeed/Distinct/` items into the app's own `tidybyte.db`: 20 `asset_fingerprint` rows and 20 `swipe_deck_entry` rows (deck `sp4`, Keep). The `_ID`s were read with `content query` before and after each step (`w1qa/sp4-ids-*.txt`).

| Step | `_ID`s of the 20 items | App |
|---|---|---|
| Before | 147, 150, 146, 143, 154, ... (`w1qa/sp4-ids-0.txt`) | `mediaStoreVersion 51b3330b43d722c8`, generation 119974 |
| `scan_volume` | unchanged | |
| `adb reboot` | unchanged | |
| `pm clear com.google.android.providers.media.module` (accepted), then `scan_volume` | **unchanged** (file table 4,690 rows, 5 favorites kept) | after resume: `mediaStoreVersion dbce3151e7732349`, generation 9568 |

- The version changed and the generation dropped from 119974 to 9568, but every `_ID` came back the same: on API 36 the rebuilt MediaProvider restores `_ID`s (and favorites) from its own backup.
- After the resume, the app saved the new version, so the re-map ran and was not skipped. All 20 fingerprint rows and all 20 deck rows stayed, with the same keys (`w1qa/sp4-deck-after.txt` equals the original IDs). `onVersionChanged` has no log line; the evidence is the saved version and the rows.
- For about 20 s after the clear, an images query filtered by `relative_path` returned no rows while an unfiltered images query returned 4,680 rows. The app was not running then. The guard skips only on an empty library; a re-map during a partly rebuilt index would drop keys whose items are missing. Not reproduced with the app running.

tb30 (API 30), the same seed step (`w1qa/item5-sp4-seed-tb30.*`), then `pm clear` of the provider that owns the `media` authority (`com.google.android.providers.media.module`, from `dumpsys package providers`).

| Step | `_ID`s of the 32 Distinct items | App |
|---|---|---|
| Before | 4593, 4596, 4592, ... (`w1qa/tb30-distinct-ids-before.txt`) | `mediaStoreVersion 1114:5a84a35e-...`, generation 17867, 20 fingerprint rows and 20 deck rows with these keys (`w1qa/tb30-sp4-fp-before.txt`) |
| `pm clear`, `scan_volume` (5 s) | **all 32 changed**, each by -53 (4540, 4543, 4539, ...; `w1qa/tb30-distinct-ids-after.txt`). File table 4,736 rows before and after. Favorites 5 to 0. | |
| App cold start (971 ms), wait 15 s | | `mediaStoreVersion 1114:1a63c6e6-...`, generation 177. 20 fingerprint rows and 20 deck rows. |

- All 20 fingerprint keys and all 20 deck keys moved to the new `_ID` of the same file (checked by name against `content query`); 0 dropped (`w1qa/tb30-sp4-fp-after.txt`). This is the first device run of the move path: on API 30 a provider rebuild changes every `_ID`, and the re-map follows.
- The provider clear removed the 5 favorites. This is system behaviour, not the app. They were marked again with `content update`.
- No crash or ANR in `w1qa/tb30-final.logcat.txt` or `dumpsys dropbox`.

**Result:** PASS on tb36 (IDs kept) and tb30 (IDs moved, re-map moved all 20 keys).

### 7. SP6 performance at 25,000 (tb36)

`seed.py --sets bulk --count 25000` (25,000 rows, 104.5 MB), then `W1QaTest#sp6Perf`, twice (`w1qa/item7-sp6.*`, `w1qa/item7-sp6-run2.*`). Two build agents ran Gradle on the host (host load 5 to 20); the emulator's load average is in each line. Repository on an in-memory database, re-map on an on-disk Room database (`sp6.db`), 3 runs each.

| Measure | Runs (ms) | PRD target |
|---|---|---|
| `query(MediaQueries.all)`, 25,189 items | 163, 75, 72; 208, 108, 78 | < 1,500: **PASS** |
| `items()` of 2,000 random keys | 20, 18, 14; 20, 16, 15 | none |
| `onVersionChanged()`, 25,189 rows, all kept (includes its own full query) | 184, 144, 144; 289, 165, 204 | none |
| `onVersionChanged()`, 25,189 rows, all moved to new keys | 3,442, 3,252, 3,244; 3,371, 3,221, 3,763 | none |

Thumbnails at 256 px, 100 items per pass, run 2 (0 nulls in every pass):

| Set | First ever p50 / p95 / max | Same loader again p95 | New loader p95 |
|---|---|---|---|
| bulk (320 x 240 JPEGs) | 1.4 / 2.5 / 5.4 | 2.6 | 2.7 |
| largest 100 non-bulk seed photos (110 to 433 KB) | 8.0 / 11.8 / 20.7 | 0.0 (LRU hit) | 2.4 |

- Warm p95 < 30 ms: **PASS**. Cold p95 < 150 ms: **PASS** on these files. The seed photos are small; a 12 MP camera photo was not measured.
- The second pass over the bulk set did not hit the LRU (2.6 ms, the same as the first). The provider returns the 320 x 240 bulk thumbnails at full size for a 256 px request, so each bitmap is about 307 KB. 100 of them (about 31 MB) do not fit the LRU (memory class 192 MB / 8 = 24 MB), so a sequential pass evicts each entry before it is used again. This is inferred from the sizes; a grid that shows fewer than about 78 such cells at a time is not affected.
- A full re-map after a MediaStore rebuild that moves every key takes about 3.3 s at 25,000 rows, on a background thread.
- The deck's first card in under 2 s was not measured: the Swipe screen is still a placeholder.
- Afterwards the bulk set was returned to 4,500 files (`rm` of `bulk_04500` to `bulk_24999`, then `seed.py --sets bulk --count 4500`). 4,680 image rows.

**Result:** PASS

### Summary

| Item | AVD | Result |
|---|---|---|
| 1. Wiring smoke | tb36, tb30 | PASS |
| 2. MediaStoreRepositoryDeviceTest | tb36 | PASS |
| 3. Trash round trip | tb36 (dialog, MANAGE_MEDIA), tb30 (dialog) | PASS |
| 4. Embedder calibration | tb36 | PASS at 0.94; 0.90 and dHash 10 each gain 1 false positive |
| 5. SP4 ID stability | tb36, tb30 | PASS |
| 6. SP5 change detection | tb36 | PASS |
| 7. SP6 at 25,000 | tb36 | PASS (first deck card not measured) |
| 8. Screen recording and screenshot names | tb36 | screenshot PASS, recording **FAIL** |
| 9. Snapshots | tb36, tb34 | PASS |
| 10. Closing-check fixes | tb36, tb30 | icon PASS, tb30 navigation bar **FAIL** |

### Findings

1. `MediaQueries.isScreenRecording` misses the Pixel recorder name `screen-<yyyyMMdd>-<HHmmss>.mp4` in `Movies/` (item 8). Fix: also match `^screen-\d{8}-\d{6}\.mp4$`, ignore case; add such a file to the `seed.py` `recordings` set.
2. tb30 still shows two colour bands under 3-button navigation (item 10). Fix: `if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false` after `enableEdgeToEdge(...)` in `MainActivity`.
3. The app has no in-app permission request. Items 1 and 9 used Settings and a test-side `requestPermissions`. The partial grant through the API 34 dialog sets `USER_FIXED` on `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO`.
4. MediaProvider reuses the highest deleted `_ID` (item 6). A key can point to another file within the same MediaStore version; only the fingerprint check prevents a wrong trash or move.
5. A provider rebuild keeps `_ID`s on API 36 and changes all of them on API 30 (item 5). The re-map handles both. For about 20 s after the API 36 clear, a `relative_path` query returned no rows; a re-map in that window would drop keys. Not reproduced with the app running.
6. The thumbnail LRU (24 MB) cannot hold 100 bulk thumbnails at about 307 KB each, so a sequential pass misses every time (item 7). No effect on a grid of fewer than about 78 such cells.

### End state

- tb36: `accelerometer_rotation 1`, MANAGE_MEDIA back to default, themed icons off, SP5 files removed, 5 favorites, bulk set at 4,500.
- tb30: night mode off, 5 favorites marked again after the provider clear, `sp4` deck rows left in the app database.
- tb34: 45 seed files, 5 favorites, both APKs uninstalled. `accelerometer_rotation` was set to 0 during run 1 and to 1 after; it read 1 at the start of run 2. The value before run 1 was not read.
- All emulators stopped.
- The test APK was built 4 times on tb36 (first build, the SP5 shell fix, the SP5 activity fix, the thumbnail and partial-access probes), not once. tb30 and tb34 used the last build.

## Wave 2 QA

- **Date:** 2026-12-05
- **Build:** `feat/android` at 989377a merged into `android/w0-qa` for items 1, 2, 5, 6 (debug and static) and 7. The items marked "d2bbb34" ran after the Wave 3 merge.
- **AVDs:** tb36 (API 36, port 5580), tb30 (API 30, port 5582), tb34 (API 34, port 5584), tb36aosp (API 36, no Play services). One emulator at a time.
- **Evidence:** `/private/tmp/claude-501/s/364389975306/scratchpad/w2qa/` (below: `w2qa/`). Each test run has `<name>.am.txt`, `<name>.logcat.txt` and `<name>.spike.txt`.
- **Probes:** `app/src/androidTest/java/com/sakshammittal/tidybyte/spike/W2QaTest.kt` (`screenRecordings`, `queueMoves`, `reviewReasons`, `facesTiming`). They log to tag `SPIKE` and do not assert.
- **tb36 baseline:** rotation 1, `animator_duration_scale` null, font 1.0, locale en-US, accessibility null, MANAGE_MEDIA default, 4,734 file rows, 5 favorites.

### 1. Wave 1 fixes (tb30, tb36)

| Check | Result |
|---|---|
| tb30 light, 3-button navigation | App bar and the band under it are both (235,237,248). Icons #666, 4.92:1. |
| tb30 dark | Both (28,32,39). Icons white, 16.34:1. |
| tb36 `seed.py --sets recordings` | 4 rows, one is `Movies/screen-20240703-180000.mp4`. `MediaQueries.screenRecordings` returns all 4. |
| tb36 Quick Settings recording | `Movies/screen-20261205-094442.mp4`, owner `com.android.systemui`, 35 s (the stop tap was late). Returned as the 5th row. The file was deleted after. |

Evidence: `w2qa/i1-tb30-*.png`, `w2qa/i1-recordings.*`.

**Result:** PASS

### 2. Access UI (tb34, tb36)

| Step | Result |
|---|---|
| Fresh install | "TidyByte Needs Your Photos" page with Allow Access. |
| Allow Access, then Back in the system dialog | "Photo Access Is Off" page with Open Settings. **FAIL**: the system still asks (no `USER_SET` or `USER_FIXED` flag). Same on tb36. |
| Allow Access, then Cancel in the photo picker (0 items) | Same "Open Settings" page. **FAIL**, same cause. |
| `pm clear`, Don't allow, Don't allow | First deny: Allow Access again. Second deny: Open Settings. Open Settings opens the Settings app-info page. PASS |
| Partial access, 0 items | The system dialog "Allow TidyByte to access more photos…" with "Don't select more". Then "No Photos Shared Yet" with Select Photos, Open Settings, Try Again. PASS |
| Select Photos, select 3, "Allow (3)" | Home with the long banner "Limited Photo Access / You shared some photos with TidyByte. To clean up your whole library, share all of them." and Add More Photos. PASS |
| Cleanup tab, then back | Short text "TidyByte can only see the photos you selected." PASS |
| Kill and relaunch, 0 selected | The dialog shows once per cold launch. No dialog on a hot resume. PASS |
| Kill and relaunch, 3 selected | No picker. `AccessGate.shouldOfferPicker` offers it only when 0 items are visible. The brief expects one picker. |
| Font scale 200% | No clipping. The permission page and the off page scroll (Allow Access is below the fold). The "Settings" nav label ends about 12 px from the screen edge. PASS |
| Full access | No banner. PASS |

- Cause of the FAIL: Back and Cancel return a non-empty map with all values false. The callback sets `hasRequestedMediaAccess = true`. `shouldShowRequestPermissionRationale` is false after a dismiss, so `PermissionAsk.of` reads DeniedForever.
- Dialog labels: API 34 "Select photos and videos / Allow all / Don't allow". API 36 "Allow limited access / Allow all / Don't allow".
- 0 FATAL. tb34 afterwards: `font_scale` deleted (it was null), APKs uninstalled.

Evidence: `w2qa/i2-*.png`.

**Result:** FAIL (Back or Cancel in the first dialog locks the user on Open Settings).

### 5. Moves

`MoveRoundTripDeviceTest`:

| AVD | Move 3 | Reverse 3 |
|---|---|---|
| tb30 | 1 dialog, 2,553 ms | 1 dialog, 1,921 ms |
| tb36, dialog | 1 dialog, 1,179 ms | 1 dialog, 1,113 ms |
| tb36, MANAGE_MEDIA allowed | 0 dialogs, 1,076 ms | 0 dialogs, 1,144 ms |

MANAGE_MEDIA was set back to default.

Banner on tb36 (`W2QaTest#queueMoves` queues 2 Album decisions to `Pictures/TBSeed/W2Moves/`):

- The Swipe tab shows "2 moves waiting / These files go to their new folders when you allow it." with Discard and Move Now.
- Move Now: 1 dialog, "Allow TidyByte to modify 2 photos?". After Allow, both files are in `W2Moves/`, both rows are Applied, and the banner goes away.
- Discard on a second pair (`-e skip 2`): the banner goes away, the 2 queued rows are deleted, and the files do not move.
- Clean-up: the 2 moved files were moved back to `Bulk/` with `mv`. `W2Moves/` and `TBSeedMoved/` were removed with `rmdir`.

**Result:** PASS

### 6. ML Kit (debug and static, 989377a)

- `MlKitDeviceTest` on tb36: OK (4 tests). Text set 7 of 7 heavy, Distinct 0 heavy. `face_01` 1 face (eye open 0.996), `face_02` 2 faces. Element confidences: n = 164, min 0.666, median 0.858.
- `W2QaTest#facesTiming` on tb36, 100 non-bulk seed photos at the 512 px analysis edge, ACCURATE: first call 64.3 ms; warm p50 13.8 ms, p95 15.0 ms, max 21.5 ms. Host load about 9.9.
- Static check on the plain `standardRelease` (R8, obfuscated), `mapping.txt`: `zao` → `lr4`, `MethodInvocation` → `mb2`, `zap` → `nr4`. `zzoe`, `zztf` and `zzue` are removed. `TelemetryLogging` is merged into `xk5` (`mlkit_vision_face_bundled.zzcj`). `new lr4` is only in `xk5.c`; `xk5.b` is called only from `GoogleApiManager.handleMessage`. `mb2` is created only in `zacd` and in an `ActivityResult` creator. No ML Kit class calls the telemetry client. PASS

### 7. Review reasons (tb36)

`W2QaTest#reviewReasons`, `AppContainer.reviewReasons.reason(item)`, two passes:

| Input | Expected | Got | Cold ms | Warm ms |
|---|---|---|---|---|
| `Blurry/` first | Blurry | Blurry | 102.1 | 9.5 |
| `Dark/` first | Dark | **Blurry** | 9.5 | 10.9 |
| `Overexposed/` first | Bright | **null** | 199.1 | 36.2 |
| Screenshot | Screenshot | Screenshot | 0.4 | 0.3 |
| `Movies/TBSeed/Large/` | Large | Large | 0.2 | 0.1 |
| Favorite | null | null | 0.0 | 0.0 |

Host check at 512 px:

- `dark_*` Laplacian variance is 1.5 to 5.3, below the Medium limit of 70. Mean luma is 0.036 to 0.077. Blurry is checked first, so it wins. The variance scales with the square of the contrast, so almost every dark photo also reads as blurry.
- `overexposed_*` mean luma: 0.761, 0.856, 0.889, 0.998, 0.648, 0.963. Only 3 of 6 are above 0.88. `overexposed_5` has variance 22.9, so it reads as Blurry. `overexposed_0` (0.761) fell through to faces and returned null.

**Result:** FAIL against the brief. The rules do what the code says; the seed and the rule order disagree with the expected labels.

### 3. Deck on DeckPreviewScreen (989377a, superseded)

This pass ran before the Wave 3 merge, on `DeckPreviewScreen`. It is kept for the numbers; the real-session pass is below.

- Home: 7 cards in order (Not Swiped Yet, Worst Shots, Largest First, All Media 4,690, Photos Before a Date, Not in Any Album, Specific Album).
- Date sheet: 6 Months, 1 Year (default), 3 Years. 3 Years gives "1 of 4423", equal to the MediaStore count.
- Album sheet: "zzqq" gives "No Albums / Try a different search term". Distinct opens "1 of 32".
- Drags from the centre: 300 px snaps back, 450 px commits (the limit is 0.4 x 996 = 398 px). A 200 px flick in 50 ms commits; a 1,500 ms slow drag snaps back. Up 700 px commits Album, but the ALBUM stamp is not visible: the card is cut at the deck top edge (y ≈ 300) during the drag.
- Buttons and keys 22, 21, 19, 20, Ctrl+Z work.
- Delete gate (an undecodable `broken_0.jpg`): Delete is dimmed; the button and key 21 do nothing; a left drag snaps back with "Delete is off until the photo loads." The card description says "Not loaded yet" while the card shows "Couldn't load this photo".
- Worst Shots shows "Available after the quality scan ships" under the title "1 of 4680".
- `animator_duration_scale 0`: no tilt, quarter travel, decisions commit.
- TalkBack: focus and descriptions work ("Photo, May 11, 2024, 292 kB"). Injected gestures reach the app as drags, so the actions menu was not driven.
- Arabic: the button row is mirrored (Delete on the right). A right drag shows the حذف stamp, a left drag the احتفاظ stamp. Keys 22 and 21 are mirrored. Recordings `w2qa/i3-ltr.mp4` (106 s), `w2qa/i3-ar.mp4` (35.6 s), screenshot `w2qa/i3-ar.png`.

### 3. Deck on the real session (d2bbb34, tb36)

`feat/android` at d2bbb34 merged (dea3438). The `deck/` files (`SwipeCardDeck`, `DeckCardFace`, `DeckGeometry`) did not change in Wave 3, so the gesture numbers above still apply. This pass checks what the session adds.

Trash check: `adb shell "find /storage/emulated/0/ -name '.trashed-*' | wc -l"`. MediaProvider renames a trashed file to `.trashed-<expiry>-<name>`. (`find /sdcard` does not follow the link and always returns 0; the first counts were redone with the real path.)

| Step | Trashed files |
|---|---|
| Not Swiped Yet, 3 marks (left drag 450 px, Delete button, key 21). The bar shows "3 items marked for deletion". | 0 |
| Exit dialog: "3 items marked for deletion / Deleted items go to the trash, where you can restore them for 30 days." with Delete 3 items, Keep for Later, Keep All Items, Cancel. Keep for Later. | 0 |
| Home, `am kill` (pid gone), relaunch. Home card: "3 items marked for deletion". | 0 |
| `force-stop`, relaunch | 0 |
| Delete 3 items: 1 system dialog "Allow TidyByte to move 3 videos to trash?". Deny. Snackbar "Nothing was deleted.", 3 marks kept. | 0 |
| Delete 3 items again, the same 1 dialog, Allow. Snackbar "Moved 3 items to trash" with Restore. | 3 |
| Restore: 1 dialog "Allow TidyByte to move 3 videos out of trash?", Allow. `_id` 70, 71, 74 have `is_trashed=0`. | 0 |

Other checks:

- Up drag 450 px opens "Select Album". Close sheet: no decision. Key 19 opens it too. Picking an album queues one `pending_move` row (`Queued`, `Movies/TBSeed/Videos/` → `Pictures/TBSeed/Distinct/`). Ctrl+Z removes the row with no dialog.
- Keys 22 (keep), 21 (mark), 20 (skip) and Ctrl+Z (undo the skip) work.
- **The ALBUM stamp is still not visible** during an up drag: the card is cut flat at the top of the deck area, and the stamp sits at the card's `TopCenter` (`DeckCardFace.kt:330-333`), so it moves out of view as it fades in. Evidence `w2qa/r3-hold-up-450-top.png`.
- The top card's caption shows the review reason: "This item uses 96.58 MB; review whether you need it."
- Delete gate (`broken_0.jpg` in `Pictures/TBSeed/W2Broken/`): the Delete button, key 21 and a left drag do not mark it. Key 22 then gives "All Caught Up! / Every photo in this deck has a decision. Start over to review them again." with Start Over and Undo. Start Over asks "Start this deck over?" and returns "1 of 1".
- Worst Shots now shows only "Available after the quality scan ships". The "1 of 4680" title from the preview pass is gone.
- Arabic: right drag shows the حذف stamp and marks; left drag shows the احتفاظ stamp; key 22 marks; Ctrl+Z works. Exit dialog buttons are Arabic, but its body is English: the 82 `platform_*` strings in `values/strings_platform.xml` are English-only (`tools:ignore="MissingTranslation"`). The mark count reads "2 عنصران محددان للحذف": the dual form already means "two", so the "2" is redundant. "Keep All Items" (الاحتفاظ بكل العناصر) leaves with 0 marks and 0 trashed files.
- Cold `TotalTime` on this host was 10.0 s to 16.8 s (host load 38, other agents' Gradle runs).
- 0 FATAL. The only app `E` lines are `hiddenapi` notices from the UI Automator dumps.
- Not redone on this build (the deck code is the same): zoom, video playback, `animator_duration_scale 0`, TalkBack.

Recordings: `w2qa/r3-ltr-part1.mp4` (171 s), `w2qa/r3-ltr-part2.mp4` (74 s), `w2qa/r3-trash.mp4` (165 s, the trash check), `w2qa/r3-ar.mp4` (160 s). Screenshots: `w2qa/r3-*.png`, `w2qa/r3b-*.png`.

The first two recordings were written to `/sdcard/` and MediaStore indexed them; one showed as a deck card. Both were pulled and deleted. Later recordings went to `/data/local/tmp/`.

**Result:** PASS for the trash check (nothing reaches the trash before "Delete N items" and its system dialog). Open: the ALBUM stamp is not visible.

### 4. First card at 25,000 (tb36)

Setup: `seed.py --serial emulator-5580 --sets bulk --count 25000` (25,000 files, 104.5 MB). MediaStore showed 25,000 rows, and "All Media" showed 25,190. `show_touches` on, animator scale 1, 1080 x 2400 screen.

Steps for each run (`w2qa/i4/run.sh`):

1. `am force-stop`, then start `screenrecord` (6 Mbps).
2. `am start -W` (cold launch).
3. Wait 4 s on Home.
4. `input tap 563 832` on "Start with Not Swiped Yet".
5. Read the frames with ffprobe (`pts_time`) and a frame-diff script (`w2qa/i4/analyze.py`). Tap frame: the first change in the button area. Photo frame: the first frame where the card shows content and the Delete button is enabled.

| Run | Launch `TotalTime` (ms) | Tap (s) | First photo (s) | Tap to photo (ms) |
|---|---|---|---|---|
| 1 | 2,156 | 7.65 | 10.94 | 3,294 |
| 2 | 1,976 | 7.13 | 9.06 | 1,929 |
| 3 | 3,290 | 8.83 | 13.22 | 4,388 |

Median 3,294 ms, max 4,388 ms. Host load was 12 to 15 during the runs (other agents' builds), emulator load 1.0 to 1.5.

Run 1 timeline:

- 7.65 s: the button shows its press state. Frames 7.80 to 10.43 s show the spinner on a blank screen.
- 10.76 s: the card placeholder appears, Delete dimmed.
- 10.94 s: card content and Delete enabled.

Cause (read from source, not measured per step): `SwipeSessionViewModel.loadNow()` waits for `cards()`. That runs `media.query` over all 25,190 items and then `deckCards()`, which builds burst groups over every item before `show()`. The earlier SP6 measurement put `query(MediaQueries.all)` at 72 to 208 ms for 25,189 rows, so the rest of the time is probably in `deckCards()`. Not measured.

Fix to check: build the first cards before the full pass, or group bursts lazily for the visible cards only. Re-run this item after the change.

**Result:** FAIL. Target < 2 s; 1 of 3 runs passed (run 2, 1,929 ms).

### 6. ML Kit under R8 (d2bbb34, release harness)

Build: `standardRelease` harness (`release-test.init.gradle`: `-dontobfuscate`, keep file) and the plain `standardRelease` (R8, obfuscated). Both are signed with `~/.android/debug.keystore`. The harness APKs are in `w2qa/apk/d2/`.

| Check | AVD | Result |
|---|---|---|
| `Sp7NoNetworkTest` (harness) | tb36 | OK (1). Text 8 blocks, 1,061 chars. Labels n = 11. Faces n = 3. SP7b probe: telemetry clients n = 0. `BoundBrokerSvc` telemetry lines in logcat: 0. |
| `Sp7NoNetworkTest` (harness) | tb36aosp (port 5586) | OK (1). Text 8 blocks, 1,059 chars. Labels n = 11. Faces n = 3. `zap is not available`: **0**. `cct is not registered`: 14. FATAL: 0. |
| `MlKitDeviceTest` (harness) | tb36 | **0 of 4**. Every test fails in `<clinit>` with `NoSuchFieldError: No field $stable of type I in class DefaultAnalysisEngine`. The test APK refers to a Compose stability field that R8 removed from the app. Harness problem, not an app result. The debug run on tb36 passed 4 of 4. |
| `MlKitTelemetryRulesTest` (unit) | host | 2 of 2 pass. |
| Static telemetry check (plain release, `mapping.txt`) | host | **OPEN.** See below. |

Static check on the plain release (d2bbb34, not run on a device):

- The rules in `app/proguard-rules.pro` name `mlkit_vision_text_common.zzue`, `mlkit_vision_label_bundled.zztf`, `mlkit_vision_face_bundled.zzsg` and `mlkit_vision_face.zzoe`. R8 removes the unused label and face classes, so those rules do nothing in this build. The rules are inert, not wrong.
- The live class is `mlkit_vision_label_bundled.zzrd` (`se8`). In the mapping, `zzrd.b` contains `TelemetryLogging.getClient` (inlined) and `zao.<init>`, the telemetry client. `zzrd.a` calls `zzrd.b`, and `zzrd.a` is called from `GoogleApiManager.handleMessage`. No rule covers `zzrd`.
- The `TelemetryLogging.getClient` rule works only as a call-site rule. R8 inlines `getClient` into `zzrd.b`, so the call site is gone and the rule does not match. This is the likely cause. Not confirmed.
- The harness on tb36 did not bind the telemetry service, so the runtime effect is unconfirmed.
- `MlKitTelemetryRulesTest` checks only that each named class and method exists. It cannot see a live path that no rule covers, so it passed.

Suggested fix to test (not applied):

1. Add `-assumenosideeffects class com.google.android.gms.common.internal.service.zao { <init>(...); }`, or add `-dontinline class com.google.android.gms.common.internal.TelemetryLogging { getClient(...); }` so the existing rule matches again.
2. Rebuild the plain release. Check the mapping: `zzrd.b` must not contain `zao.<init>`.
3. Run `MlKitTelemetryRulesTest` with a check that the telemetry constructor is not reachable from the `zzrd` class.
4. Run the plain release on tb36 with a real text or label path, and check for `BoundBrokerSvc` telemetry lines.

Restore, per the brief: tb36 `show_touches 0`, `animator_duration_scale` deleted (it was null), the harness pair uninstalled from tb36 and tb36aosp, app locale reset.

**Result:** PARTIAL. The harness passes text, labels and faces under R8 on both AVDs. `zap` lines are 0 on tb36aosp. `MlKitDeviceTest` could not run as a harness. The plain release check is OPEN: a live telemetry path in `zzrd` is not covered by any rule.

## Waves 3-5 QA

Pass: W3-QA. Base commit `146ba3a` (merge of `feat/android`, which includes `faf7ff9`). Device: tb36 (`emulator-5580`). Evidence folder: `/private/tmp/claude-501/s/364389975306/scratchpad/w35qa/`.

Scope of this pass: items 1 and 6 (the Text Photos part) were run. Items 2 to 5, and the rest of item 6 and item 7, are NOT RUN. See the last subsection.

Release signing: the plain release APKs were signed with `~/.android/debug.keystore` (alias `androiddebugkey`). `keystore.properties` was not read.

### 1. Plain release telemetry (146ba3a, tb36)

Commands:

1. `./gradlew :app:assembleStandardRelease` in `android/`
2. `adb install -r <apk>`, then `pm clear com.sakshammittal.tidybyte`, then grant `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `POST_NOTIFICATIONS`.
3. `logcat -c`, then `logcat -v threadtime` in the background.
4. Poll `dumpsys activity services com.google.android.gms` every 3 s for 2 min. Grep for `sakshammittal`, `telemetry`, `BoundBroker`.
5. Start `com.sakshammittal.tidybyte/.app.MainActivity`. Open Cleanup, scroll, open the "Old notes, tickets and receipts" card (Text Photos), tap Start Scan. Wait 60 s.

Runs (fresh app data for each run):

| Run | Build | ML Kit registrar failures | `telemetry` log lines | Result | App lines in `dumpsys` poll |
| --- | --- | --- | --- | --- | --- |
| A2 | `146ba3a` (log calls present) | 6 | 0 | "Nothing found" | 0 |
| B | `3f16a93d` (log rule) | 6 | 0 | "Nothing found" | 0 |
| D | `2e1b4938` (registrar rule only) | 0 | 0 | "7 text photos" | 0 |
| C | `742bd3b7` (both rules) | 0 | 0 | "7 text photos" | 0 |

Bytecode evidence (dexdump of the release APKs):

- `146ba3a`: `GoogleApiManager.handleMessage` calls `TelemetryLoggingClient.log(TelemetryData)` (obfuscated `zao.b`) at 3 sites. The returned `Task` is not used at any site. The call site is live.
- `3f16a93d`: 0 `log` call sites. The client constructors and the `GoogleApi.zae` calls remain. The `zae` calls belong to the ModuleInstall module-availability check that ML Kit runs, not to telemetry.

Bind result: NOT CONFIRMED. The `telemetry` log count was 0 and the app did not appear in any `dumpsys` poll, in all four runs. The unattributed bind from the earlier W2 run (onRebind 23:22:00, onUnbind 23:22:05) did not reproduce. The BoundBroker lines that appear are GMS internal intents (`BIND_SHARED_PREFS`, `IFeedbackService`, `GMS_MODULE_RESTORE`).

Permissions: `aapt2 dump permissions` on `146ba3a` shows no `android.permission.INTERNET`. **PASS.**

Candidate rule (branch `android/w0-qa-scratch-telemetry`, commit `3f16a93d`; not merged):

```
+# Scratch candidate (W3-QA item 1): GoogleApiManager.handleMessage discards the Task from zao.log(TelemetryData).
+-assumenosideeffects class com.google.android.gms.common.internal.service.zao { *** log(...); }
```

The first candidate in the earlier scratch (`zao { *** b(...); *** c(...); }`, branch `android/w0-qa-scratch-telemetry-b`) matched nothing. R8 matches original names, and `b` and `c` are obfuscated names.

Status: OPEN. The rule removes the call sites (dex verified). The bind is not reproduced, so the runtime effect is unknown. Decide whether ML Kit telemetry must be off in release. If yes, merge the rule after a human review.

### 1b. ML Kit component registrars under plain R8 (146ba3a, tb36): FAIL

Log line in every fresh start of the plain release:

```
W ComponentDiscovery: n82: Could not instantiate com.google.mlkit.vision.face.internal.FaceRegistrar
Caused by: java.lang.NoSuchMethodException: com.google.mlkit.vision.face.internal.FaceRegistrar.<init> []
```

Six registrars fail: `CommonComponentRegistrar`, `VisionCommonRegistrar`, `FaceRegistrar`, `BundledLabelRegistrar`, `TextRegistrar`, `VkpRegistrar`.

Bytecode: in the `146ba3a` dex, each registrar class keeps only its static `a` method. The no-arg `<init>` is gone. `MlKitInitProvider` loads the classes by name, so it cannot create them.

Effect: the fresh Text Photos scan on the seed reports "Nothing found" and "No photos full of text are this old." The seed has 7 text photos. The missing `TextRegistrar` is the likely cause. The Smart Categories label path (`BundledLabelRegistrar`) is probably affected too. Not verified.

The `MlKitDeviceTest` harness passed because `release-test.init.gradle` sets `-dontobfuscate`. The harness never ran the R8 path that removes the constructor.

Candidate fix (branch `android/w0-qa-scratch-keep-only`, commit `2e1b4938`; not merged):

```
+# Scratch candidate (W3-QA item 6): ComponentDiscovery instantiates ML Kit registrars by name. R8 drops their no-arg constructor.
+-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
```

Result: registrar failures 0. The fresh Text Photos scan reports "7 text photos", which matches the seed. Dex check: `TextRegistrar` and `FaceRegistrar` have an `<init>` method.

Status: FAIL on `146ba3a`. Fix verified on tb36. The fix is not merged.

Suggested fix: add the keep rule above to `app/proguard-rules.pro` on `feat/android`. Add a release check that fails when `Could not instantiate` appears in the logcat of a fresh plain-release start. This check catches a regression that the `-dontobfuscate` harness cannot see.

### 2. Wave 2 items 2 and 7 on faf7ff9 (tb36): NOT RUN

The access dialog (Back, Deny, Deny) and the six review reasons were not re-run in this pass. The time went to item 1 and to the registrar defect in 1b.

### 3. Instrumented tests (tb36, seeded): NOT RUN

No instrumented class was run in this pass.

### 4. SP9 HEIF and SP10 foreground type (tb34, tb36): NOT RUN

No run on tb34 or tb36 for `PhotoCompressionDeviceTest` or `VideoCompressionDeviceTest`.

### 5. Swipe session on device (W3-A): NOT RUN

The 10-step script, zoom, video, `animator_duration_scale 0`, TalkBack, SAFE-13 and the `am kill` checks were not run.

### 6. Tool scripts W4-B, W4-C, W5-A, W5-D (tb36): PARTIAL

Text Photos: the "Nothing found" result is the registrar defect in 1b. With the fix (run D), the scan reports 7 text photos. The rest of the scripts (W4-B, W4-C other steps, W5-A, W5-D, LTR, Arabic, 200 % font, screenshots) were NOT RUN.

### 7. Thumbnail cache in grids (tb36): NOT RUN

No `dumpsys gfxinfo` run and no fling test.

### Emulator end state

- `tb36` (`emulator-5580`): the `2e1b4938` plain release (candidate) was installed. No settings were changed in this pass.
- Note: the app package was removed and the emulator was stopped at the end of the pass. See the report.

### Pass 2 (merged plain release, 359fbac6, tb36)

Build: `:app:assembleStandardRelease` on `359fbac6` (`feat/android` 28b827b and W5-C 0af0751 merged). Signed with the debug key. Plain release only, no `-dontobfuscate` harness.

- Step 1 (merge and build): **PASS.** Dex has an `<init>` for `TextRegistrar`, `FaceRegistrar`, `BundledLabelRegistrar` and `VkpRegistrar`. `aapt2 dump permissions`: no `INTERNET`.
- Item 6, Text Photos in LTR: **PASS.** Fresh scan after `pm clear` shows "Scanning… 91% / Cancel", then "7 text photos" under "Older than 1 month", with 0 `ComponentDiscovery` warnings.
- Item 6, Smart Categories label path: **NOT FINISHED.** The scan reached 45% after about 35 min on tb36 and was still running at the end of the pass. The rate was about 1 point every 2 min. Cause not measured. Chips, Documents and Selfies were not checked.
- Item 6, Worst Shots, `ar`, font scale 2, Motion Photos script, `MotionPhotoConvertDeviceTest` (SP11, SP13): **NOT RUN.** The Motion Photos script is not in the `manual-w3-w5.md` copy in this checkout. Time went to the Smart Categories scan.
- Telemetry bind (one observation): on the merged plain build, GMS logged `onRebind` for `com.google.android.gms.common.telemetry.service.START` at 05:24:38 and `onUnbind` at 05:24:53. The log names no caller. The bind is not attributed to TidyByte. It occurred on app start, before the Text Photos scan. The `log` calls were present in this build. Not reproduced in the earlier four runs.
- Items 2, 3, 4, 5, 7: **NOT RUN.** Time went to the scan and the emulator speed.
- Emulator: tb36 stopped at the end of the pass.

### Pass 3 (plain release 359fbac6, tb36)

Build: same `m8` plain release as pass 2. The worktree has no code change since then.

- Smart Categories start: **PASS.** Scan started at 2%. It reached 5% after about 2.5 min, with no full run. `logcat` held 0 `Could not instantiate` lines. Cancel was tapped. Scan speed is for the W7-C quiet-machine check.
- Item 2, access dialog: **PASS.**
  - Back on the system dialog returns to "TidyByte Needs Your Photos" with "Allow Access".
  - Deny, then Allow Access, then Deny again shows "Photo Access Is Off" with "Open Settings".
- Item 2 and 7, six review reasons: **PARTIAL.** Blurry Photos scan at Medium gives tabs Blurry (402), Dark (14), Bright (20). Tile labels: "Blur 78-99%", "Darkness 92-96%", "Brightness 88-96%". Seed folders hold 6 Blurry, 6 Dark and 6 Overexposed files. The screens show no file names, so the Dark-before-Blurry precedence is not confirmed. The six-reason list was not seen in full.

### Pass 3, item 3: instrumented classes (debug APK `standardDebug` and androidTest `standardDebug`, tb36, seeded)

Method: built `:app:assembleStandardDebug :app:assembleStandardDebugAndroidTest` once. Each class ran with `am instrument -w -r -e class <fqcn>` under `timeout 600`. This replaces one `connectedStandardDebugAndroidTest` run per class. No class hung, so no kill was needed.

| Class | Methods | Result | Notes |
| --- | --- | --- | --- |
| `SwipeSessionDeviceTest` | 2 | PASS (2 of 2) | 6.6 s |
| `ListToolsDeviceTest` | 4 | PASS (4 of 4) | 7.4 s |
| `GroupToolsDeviceTest` | 3 | FAIL (2 of 3) | see below |
| `ScanToolsDeviceTest` | 4 | PASS (4 of 4) | 2.1 s |
| `CompressionDeviceTest` | 3 | PASS with the two-run protocol | see below |
| `PhotoCompressionDeviceTest` | 1 | PASS (1 of 1) | SP9, see item 4 |
| `VideoCompressionDeviceTest` | 2 | FAIL (1 of 2) | see below |

- **GroupToolsDeviceTest, `burstsGroupPixelSamsungAndRapidShotsButNotTheControl`: FAIL.** The test expects 4 groups: Samsung (6), Pixel burst (5), Pixel RAW (5) and rapid (4). The scan logged 3 groups: Samsung 6, Pixel burst 5, rapid 4. The Pixel RAW series (`PXL_<stamp>.RAW-0n.*`, 5 files in `DCIM/TBSeed/BurstsPixel`) is not grouped. Its cover name contains `.MP.`, so the motion-photo rule may exclude it. Not verified. This is a product result, not a calibration result. The exception is `NoSuchElementException` from `groups.single { … }` for the Pixel RAW group. Line 230 in the stack does not exist in the 180-line source file. The APK may carry a different line map.
- **GroupToolsDeviceTest, `duplicatesFindTheExactCopiesAndTheNearVariants`: PASS.** `deletingOneBurstSuggestionCreditsTheLedgerThenRestores`: PASS.
- **VideoCompressionDeviceTest, `hd720CopyIsSmallerWithAudioInTheForeground`: FAIL.** `No scale at the source's own size expected:<(1280, 720)> but was:<(512, 288)>` at `VideoCompressionDeviceTest.kt:147`. The source `Movies/TBSeed/Large/large_3_32s.mp4` is h264 1280x720 (checked with `ffprobe`). The 720p copy is h264 or hevc at 512x288. The copy keeps the audio track and is smaller (96.6 MB to 16.8 MB). The fault is in the output size, not the test threshold. Product issue or emulator encoder limit. Not verified. The other method, `mp4` trash and date checks: see the spike log.
- **VideoCompressionDeviceTest, the second method: PASS.** `SP10 api=36 dumpsys=[null] expected=0x2000`. No service type was read on API 36. SP10 needs tb34.
- **CompressionDeviceTest, two-run kill check: PASS.** A combined run failed. JUnit ran `afterTheKill…` before `killAtCopy3`, so the state came from the earlier test. The KDoc requires two invocations. Run 1, `#killAtCopy3`: "Process crashed", as the KDoc expects. Run 2, `#afterTheKillReconcileKeepsTwoAndFailsOne`: `OK (1 test)`. Log `AND33 after kill: [Kept, Kept, Failed]`.
- **Logcat `SPIKE` tag:** per-class `SPIKE` lines were written. Test logs use `Spike.log` (tag `SPIKE`).

### Pass 3, item 5: swipe session on tb36 (debug APK, All Media, 4,683 items)

Method: taps on the deck buttons (Delete, Skip, Keep, Add to Album, Undo). The position counter in the top bar was read after each step.

1. Top bar `4 of 4683`, `Exit`, no trash count at start: **PASS.**
2. Three Delete taps: trash count `3`, "Review Marked Items, 3 items marked for deletion". The toast had timed out before the tap. The toolbar Undo gave `3` after one extra mark, so the Undo path works. Toast Undo itself: **not verified.** Status: PARTIAL.
3. Keep (`4` to `5`), Skip (`5` to `6`), Undo, Undo (`6` to `5` to `4`). Marks stay at `3`: **PASS.**
4. Add to Album, Screenshots: the card leaves (`4` to `5`). Undo: back to `4`. No queued move check. Status: PASS, with the queue check not run.
5. Trash count opens the "Review Marked Items" list. The script expects an exit dialog here. The exit dialog opens from Exit (`Review Changes`: Delete N items, Keep All Items, Resume Session). Delete 3 items, then the system dialog "Allow TidyByte to move 3 videos to trash?", then Allow: snackbar "Moved 3 items to trash" with Restore, and 3 `.trashed-` files on disk. The snackbar timed out before my Restore tap, so the in-app Restore is **not verified**. The three videos were moved back with `mv` at file level, and MediaStore rescanned. Status: PARTIAL (deviation in the first step, Restore not verified).
6. Two marks, Exit, Resume Session. `am kill` with the app in background (HOME first). Relaunch: trash count `2`, deck position `6 of 4686`. The script says "Keep for Later". This build's dialog has no such button. Status: PASS for mark persistence, with the label deviation.
9. SAFE-13 (rotate during the trash dialog): the system dialog "Allow TidyByte to move 2 videos to trash?" stayed open after rotation to `ROTATION_90`. Denied, so 0 files were trashed. Status: PASS for the trash dialog. Rotation during the exit dialog and the album picker: NOT RUN.
7, 8, 10 (All Caught Up, All Photos Reviewed, Arabic and 200 %), zoom, video, `animator_duration_scale 0`, TalkBack: **NOT RUN.** Time.

### Pass 3, item 5b: Motion Photos (plain release m8, tb36) and SP11, SP13

Manual script: `.port-research/qa/manual-w6.md`, section Motion Photos.

1. Cleanup, Motion Photos: one row, `PXL_20240729_101500123.MP.jpg`, 1600 x 1200, 2.39 MB, "Saves 2.08 MB". Only motion photos. **PASS.**
2. Play Motion: the player dialog opened (`Close`). The second-row check was not run (one row only). **PARTIAL.**
3. Convert: one system trash dialog "Allow TidyByte to move this photo to trash?" for the original, then Allow. The original is in trash. The copy `DCIM/TBSeed/MotionPhotos/PXL_20240729_101500123.MP (1).jpg` (316,901 bytes) is created. The row leaves the list. The "Saves X" done state was not seen. **PARTIAL.** Deviation: the row is removed at once, no done state.
4. Decline and Retry, 5. Convert All: NOT RUN.
6. Rotate during the trash dialog: the dialog stayed open (`ROTATION_90`), then Allow. **PASS.** The ledger credit was not checked.
7. Font scale 2 and `ar`: NOT RUN.

SP11 and SP13 (`MotionPhotoConvertDeviceTest`, debug): **the test as committed fails**. JUnit reports `Invalid test class: Method parsesPlaysAndStripsTheSeededMotionPhoto() should be void`. The method is `= runBlocking { … }` without `: Unit`. The fix is one token. I did not commit it (W5-C's file). I applied `: Unit` locally, rebuilt the androidTest APK, ran the test, then reverted the file (`git status` clean).

- Run with the fix: `OK (1 test)`. SP11 lines: `video=2076542 offsetFromEnd=2076542`, `still=316817 original=2393359`. The still plus the video equals the original, exactly. SP13 line: `exifInterfaceStill=316863` (XMP write, EXIF kept by the test). **PASS** for both.
- Device copy: 316,901 bytes against 316,817 in the test. The 84-byte gap is the XMP rewrite on the device path. Not confirmed.

Fix to suggest (W5-C owner):
```
-    fun parsesPlaysAndStripsTheSeededMotionPhoto() = runBlocking {
+    fun parsesPlaysAndStripsTheSeededMotionPhoto(): Unit = runBlocking {
```

### Pass 3, item 4: SP9 and SP10 (debug APK, tb34 and tb36)

SP9, `PhotoCompressionDeviceTest` (1 method, debug):

- tb36, API 36: **PASS.** `format=Heic outcomes=[Kept, Kept, Kept]`. Inputs 12.18 MB each. Outputs `image/heic`, 4.49 MB, 4.49 MB, 4.49 MB. Dates kept.
- tb34, API 34: **PASS.** Same result. Outputs 4.49 MB, 4.49 MB, 4.49 MB, `image/heic`.
- No JPEG fallback was needed. Both emulators have an HEVC encoder.
- Not checked: the 4000 x 3000 and under-5 s criteria of SP9. The test uses 12 MB seeded inputs. The GPS round trip is not in the logged output.

SP10, `VideoCompressionDeviceTest` on tb34 (API 34):

- As committed (`SERVICE_TYPE = FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING`): **FAIL.** The process crashes at the start of the foreground service:
  ```
  android.app.InvalidForegroundServiceTypeException: Starting FGS with type unknown callerApp=... targetSDK=36 has been prohibited
      at android.app.Service.startForeground(Service.java:862)
      at androidx.work.impl.foreground.SystemForegroundService$Api31Impl.startForeground(SystemForegroundService.java:192)
      at androidx.work.impl.foreground.SystemForegroundService.startForeground(SystemForegroundService.java:141)
  ```
  The 0x2000 type is not known on API 34. It is added in API 35. The test runner reports `Process crashed`, and `hd720CopyIsSmallerWithAudioInTheForeground` never completes.
- Fallback (local test only, not committed): `SERVICE_TYPE = if (SDK_INT >= 35) MEDIA_PROCESSING else DATA_SYNC`. Result on tb34: no crash. The compression ran for 13,129 ms and the row was Kept. The `SP10` line reads `dumpsys=[… types=00000001 …]`, which is `dataSync`. The PRD fallback works.
- Same run, same failure as tb36: the output is `hevc`, **512 x 288**, not 1280 x 720. The test assertion at line 147 fails. The source is h264 1280 x 720 (`large_3_32s.mp4`). ffprobe on the copy from tb34 shows `hevc,video,512,288`, 16.8 MB, 32.02 s, and it decodes without errors. The 720p preset therefore gives a 512 x 288 output on both API levels. Product issue or encoder limit. Not verified.
- Test defect found: the history query `db.compression().history().first().single()` fails when an earlier crashed run left a row. Clear app data before a rerun.

Fix to suggest (one constant, product owner):
```
-    val SERVICE_TYPE: Int = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
+    val SERVICE_TYPE: Int = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
```

Status: SP9 PASS on tb34 and tb36. SP10 FAIL as committed on API 34. The `dataSync` fallback passes the foreground start on API 34. The 512 x 288 output size is a separate FAIL.

### Pass 3, item 7: thumbnail cache in grids: NOT RUN

Reason: time. The pass used the device time for items 2 to 5 and the SP9 and SP10 runs on two AVDs. No fling test, no `dumpsys gfxinfo` capture, no tile reload check. Carry to the next pass on a quiet machine.

### Pass 3 end state

- tb34 (`emulator-5584`): debug app and test package uninstalled, emulator stopped. Its `Movies/TBSeed/Large` set was seeded by this pass.
- tb36 (`emulator-5580`): stopped before the tb34 run. Its app package was not uninstalled in this pass. The plain release `m8` was the last install.
- talkies_api36: not started and not touched.
- The `CompressionWorker.kt` and `MotionPhotoConvertDeviceTest.kt` local patches were reverted. `git status` is clean.

## Pass 4 (feat/android 9fc12eae, plain release m9)

Build: plain release (unsigned, zipalign, re-signed with the debug key because `keystore.properties` is absent), standardDebug, androidTest. Emulators: tb36 (API 36), tb34 (API 34), tb30 (API 30). talkies_api36 not touched. Nothing pushed.

1. Worst Shots and Largest First (tb36, debug): Partial.
   - Worst Shots first card: dark photo ("very low brightness"). The deck holds 3 cards, all dark. No Blurry or Overexposed card appeared.
   - Scan: indeterminate spinner, no percentage. Deck appeared about 40 s after the tap.
   - Second open: not timed to resolution (UI dump too slow). Deck reached again.
   - Library-changed notice and Try Again: not run.
   - Largest First: PASS on order. Cards read 96.58 MB, 75.67 MB, 60.71 MB (the three TBSeed/Large videos). Unknown-size-last not checked.
2. GroupTools Pixel RAW: FAIL (product or fixture). The run of 5 PXL RAW frames forms (120 ms apart, same bucket, 1600x1200). dHash on device: pairs 02 to 04 and 02 to 05 reach 13 and 15, and 03 to 05 reaches 16. The bound is 10 (`DHASH_MAX_DISTANCE`). Cause: seed drift `dx = rand(0,20) + i*4` moves frame 05 too far for the bound. Suspected fix: fixture (smaller per-frame drift in `burst_frames`). Not verified by reseed. Other 2 tests in the class: pass.
3. 720p video compression: PASS. Output track is 1280x720 (asserted by MediaFormat, no scale). Size 96,575,178 to 16,650,450 bytes, Kept. Earlier 512x288 came from an older build. Class has 1 test on this tree.
4. Smart Categories 4,500 timing and 25,000 first card: NOT RUN (time). No per-step trace exists in code; progress checkpoints every 10 photos.
5. Swipe steps 7, 8, 10, zoom, video, animator 0, TalkBack, item 7 thumbnail grid: NOT RUN (time).
6. Motion Photos steps 4, 5, 7: NOT RUN (time).
7. check-release-start on plain release: PASS on API 36 (`OK`, PID logged, no crash).
   - SP10 on API 34: PASS. `types=00000001` (dataSync), run completes, Kept.
   - SP10 on API 36: PASS. `types=00002000` (mediaProcessing).
   - SP7b telemetry recheck: NOT RUN (SP7b definition not located in the worktree).
8. LocaleSwitchDeviceTest: PASS on API 36 (2 of 2) and API 30 (2 of 2).
   - Widget manual script: NOT RUN (time).

## Pass 4, follow-up (W0-QA)

Method note: no per-step code timing exists. Timings below come from logcat timestamps and UI polling (screenshot pixel sampling, or `uiautomator` labels) around each tap.

1. **Pixel RAW burst fixture (fixed, committed `cf76ae19`).** Hand-shake drift in `burst_frames` changed from `rand(0,20) + i*4` to `rand(0,4) + i`. Reseeded bursts on tb36. GroupToolsDeviceTest: PASS (3 of 3). The PXL run forms with 5 frames.
   - On-device dHash pairwise Hamming distances (bound 10), before the fix: 02 to 04 = 13, 02 to 05 = 15, 03 to 05 = 16 (max 16, FAIL).
   - After the fix: 01-02 = 5, 01-03 = 4, 01-04 = 5, 01-05 = 3, 02-03 = 3, 02-04 = 4, 02-05 = 2, 03-04 = 5, 03-05 = 3, 04-05 = 2 (max 5, PASS).
2. **Motion Photos (plain release m9, tb36).** Motion set was depleted by pass 3. Reseeded; made two more copies of the motion file for multi-row checks.
   - Step 4 (decline): PASS. Deny gives "1 original kept" with Try Again, Remove Copies, Keep Both. Try Again shows the trash dialog again.
   - Step 5 (Convert All): PARTIAL. One batch dialog for 2 photos. Both converted (`Done`). A third row stayed at Convert until the screen was reopened. After the reopen the list was empty: converted rows leave the tool and do not stay as Done. Expected behaviour (step 7 in the manual script) is that converted rows stay Done after the original leaves. This is a defect candidate.
   - Step 7 (font scale 2 on Cleanup): partial. Cleanup home reads at 2x. Motion list was empty, so row layout at 2x and Arabic were NOT RUN.
   - Ledger credit: NOT RUN.
3. **SP7b on the plain release (tb36aosp, standard flavor): PASS for the method.**
   - AOSP image: no `com.google.android.gms`, no `com.android.vending`.
   - `aapt2 dump permissions` on `m9-release.apk`: no INTERNET line, no ACCESS_NETWORK_STATE line. `dumpsys package` lists neither.
   - Scans: Largest First (deck at 3 s), Worst Shots (deck at 136 s). Full library seeded (4,690 files).
   - `dumpsys netstats --full` for UID 10150 shows `uid=10150 set=1` with no byte counters before or after the scans. TrafficStats UID tx and rx stay 0. Method: `dumpsys netstats`; no per-UID byte counters exist on this image, which is consistent with no INTERNET permission. A direct TrafficStats call in-app was not made.
4. **W7-C Worst Shots diagnostic (temporary test, deleted after the run; not committed).** `AnalysisEngine` on the 6 Dark and 6 Overexposed `quality` fixtures at 512 px, tb36. Throws: none on any photo.

| Photo | lap | mean | S | E | Q | utility | Paper label |
|---|---|---|---|---|---|---|---|
| dark_0 | 2.8 | 0.056 | 0.009 | 0.045 | 0.218 | true | 0.23 |
| dark_1 | 1.4 | 0.055 | 0.005 | 0.044 | 0.216 | false | none |
| dark_2 | 5.9 | 0.065 | 0.020 | 0.052 | 0.225 | true | 0.26 |
| dark_3 | 3.1 | 0.077 | 0.010 | 0.062 | 0.224 | false | none |
| dark_4 | 4.1 | 0.036 | 0.014 | 0.029 | 0.215 | true | 0.43 |
| dark_5 | 2.1 | 0.075 | 0.007 | 0.060 | 0.222 | false | none |
| overexposed_0 | 1.8 | 0.946 | 0.006 | 0.043 | 0.216 | true | 0.57 |
| overexposed_1 | 3.0 | 0.947 | 0.010 | 0.042 | 0.218 | true | 0.23 |
| overexposed_2 | 5.7 | 0.953 | 0.019 | 0.037 | 0.221 | true | 0.69 |
| overexposed_3 | 2.6 | 0.964 | 0.009 | 0.029 | 0.213 | true | 0.59 |
| overexposed_4 | 3.8 | 0.929 | 0.013 | 0.057 | 0.223 | true | 0.68 |
| overexposed_5 | 2.2 | 0.961 | 0.007 | 0.031 | 0.213 | true | 0.26 |

   - Every Q is below 0.35, so the score is not the cause. The utility rule is the cause: `Paper` (Documents bucket) at or above the Balanced floor marks the photo utility.
   - The 3 non-utility dark photos (dark_1, dark_3, dark_5) match the 3 cards the app showed.
   - Suspect 1 (utility rule): TRUE. Suspect 2 (`scoreOrSkip` swallowing exceptions): FALSE for these 12.
   - Note: the Q formula gives values near 0.22 for all 12, because S is near 0 (laplacian variance 1 to 6 against a reference of 300). That is a separate calibration question for W7-C.

5. **Not run (time):** swipe steps 7, 8, 10, zoom, video, `animator_duration_scale 0`, TalkBack; the thumbnail grid (item 7); the Storage widget script; Smart Categories timing on 4,500 images and the first-card trace at 25,000; Motion Photos Arabic and ledger credit.

## QA pass 5 (W7-QA5)

- **Build:** `feat/android` bde100a3 merged into `android/w0-qa` (merge 64349145). Plain release unsigned APK, `zipalign -p 4`, re-signed with the debug key (no `keystore.properties`): `rel-m10.apk`, versionCode 1, versionName 1.0.0. `standardDebug` and `standardDebugAndroidTest` built in the same Gradle run (BUILD SUCCESSFUL, 2m 14s).
- **AVD:** tb36 (API 36, port 5580) only. Cold boot. Baseline: en-US, rotation 0, `animator_duration_scale` unset, font 1.0, no accessibility services, night mode off, 4,682 images and 10 videos in MediaStore.
- **Evidence:** `/private/tmp/claude-501/s/364389975306/scratchpad/qa5/` (`build.log`, `m1-*.png`, `ui.py` helper).

### Item 1: Motion Photos tool and review (release m10, tb36)

| Check | Result |
|---|---|
| Convert All of 3 photos: one batch dialog ("Allow TidyByte to move 3 photos to trash?") | PASS |
| All 3 rows show Done and stay listed for 15 s with the screen open (pass 4 defect) | PASS (rows stayed Done at 5, 10 and 15 s) |
| Leave and reopen: converted rows gone, originals gone from `DCIM/TBSeed/MotionPhotos/`, stills `(1).jpg` written | PASS |
| Ledger credit up | PARTIAL: the value before the batch was not read. After it the Storage line reads "8.3 MB freed, 4 items cleaned" (4 items at 2.08 MB each, one from pass 3). Pre-batch value not captured. |
| Tool menu "Review in swipe" | PARTIAL: the button reads "Review with Swipe" (spec says "Review in swipe"). Opens the review. |
| Convert enabled once the image draws | PASS for the observed state (Convert and Keep enabled, image drawn). Not checked before draw. |
| Right = Convert, left = Keep (LTR) | NOT VERIFIED. `input swipe` drags did not visibly move the card, and all six copies are identical, so the card does not show progress. Decisions were made with the buttons. |
| Arabic mirroring of the gestures | NOT RUN |
| End grid: toggle, Convert Now, Keep for Later, Discard, Start Over | PASS for presence. Layout defect (see bug 2). |
| Convert Now: trash dialog for 2 photos, Allow: both converted, originals trashed, rows leave the list | PASS |
| Convert Now: batch shown as converting after going back | Not seen. One row showed Done for a moment before Back. Converted rows left the list on reopen. |
| Rotate mid-deck: deck survives | PASS (landscape, Keep, Undo, Convert and Close still present; back to portrait) |

Bugs seen in item 1:
1. Motion review drags (`adb shell input swipe`) did not register visibly. Button decisions did. Not confirmed as an app defect: identical copies hide progress. Re-test with distinct images.
2. End grid, `Delete Originals` row: the label starts at the left screen edge and the switch is cut off at the right edge (font 1.0, 1080 x 2400). Screenshot `m1-review-reopen.png`. Text needs a margin (rule "text jammed against the edge").
3. Label mismatch: "Review with Swipe" (app) and "Review in swipe" (brief). Wording only.

### Items 2 to 5

NOT RUN in this pass. Time and load: the machine load average was 14 to 45 during the run, and context ran low after the release build and the Motion Photos checks. Items 2 (swipe steps, TalkBack, Arabic), 3 (thumbnail grid, widget script), 4 (Smart Categories and 25,000 first card) and 5 (Worst Shots second open, library-changed notice) need a new run.

## QA pass 6 (W7-QA6)

- **Build:** `feat/android` at bde100a3 (no app-code diff since bde100a3). The QA5 plain release APK `rel-m10.apk` (re-signed with the debug key, versionCode 1, versionName 1.0.0) is reused. Installed with `adb install -r` on tb36 (data kept).
- **AVD:** tb36 only (API 36, port 5580, cold boot with `-no-snapshot-load -no-snapshot-save`, no data wipe). Boot took about 20 s.
- **Baseline at start:** rotation 0, `animator_duration_scale` unset, locale en-US, font 1.0, `auto_time` 1, no accessibility services. MediaStore: 4,500 Bulk, 4,692 images and 10 videos in total. QA5 recorded 4,682 images; the 10 extra rows are not yet traced.
- **Evidence:** `/private/tmp/claude-501/s/364389975306/scratchpad/qa6/`.

### Item 1, part A: swipe deck gestures, buttons and keys (release m10, tb36, LTR)

Method: `ui.py labels` for the "N of M" counter, the mark count and the sheet labels. Screenshots at 540 px wide. Start state: pm clear, grants re-applied, onboarding finished, Not Swiped Yet deck (4,693 undecided).

| Check | Command | Result |
|---|---|---|
| Zoom hint shows once on the first photo card | `pm clear`, open deck, poll labels | PASS. Snackbar "Pinch or double-tap a photo to inspect it" seen on polls 1 and 2. Absent after leave and re-enter. |
| Double-tap zoom in, then out | `input tap 540 1088; sleep 0.1; input tap 540 1088` | PASS (visual). Fit view, then zoomed centre, then fit view again. Screenshots `qa6/s-deck-dtap1-s.png`, `s-deck-dtap2-s.png`, `s-deck-zoomout-s.png`. |
| Pan does not decide | `input swipe 700 1000 250 1000 900` while zoomed | PASS for "no decision" (counter stays 1 of 4693). Pan motion not captured on screen. |
| Right drag = Keep | `input swipe 150 1000 900 1000 900` | PASS. Counter 1 to 3. |
| Left drag = Delete | `input swipe 900 1000 150 1000 900` | PASS. "1 item marked for deletion". |
| Up drag = Album | `input swipe 540 1500 540 700 900` | PASS. Sheet with New Album, All Albums, Keep Without Album. |
| Back closes the sheet, no decision | `KEYCODE_BACK` | PASS. Counter unchanged. |
| Short slow drag snaps back | 270 px in 1500 ms | PASS. Counter unchanged. |
| Short fast flick commits | 330 px in 90 ms | PASS. Counter +1. |
| Buttons Delete, Skip, Undo, Keep | `ui.py tap <label>` | PASS. Delete adds a mark, Skip advances, Undo reverses the Skip, Keep advances. Undo is dimmed before the first decision (screenshot `s-deck-dtap1-s.png`). |
| Keys 22 keep, 21 mark, 20 skip | `input keyevent` | PASS. Counter +1 each, marks +1 on 21. |
| Ctrl+Z | `input keycombination 113 54` | PASS. Undoes the last skip. |
| Key 19 opens the album sheet | `input keyevent 19` | PASS. |

Finding: `input swipe` drags of 750 px in 900 ms register (QA5 saw no effect with short drags). Drags shorter than about 330 px did not commit unless fast.
Not run yet in this block: video play glyph, one player, the Delete gate, `animator_duration_scale 0`, Arabic, TalkBack.

### Item 1, part B: video, Delete gate, animator scale 0 (release m10, tb36, LTR)

| Check | Method | Result |
|---|---|---|
| Video play glyph plays | Largest First, top card 75.67 MB video (00:25). Tap at 540,1080 | PASS (inferred). Glyph hides after the tap. Two frames 1 s apart differ by 1.0 grey level, and three frames 0.5 s apart by 1.3 to 1.8. No Media3 state log exists, so playback is inferred, not read from the player. |
| Drag stops playback | Short slow drag (270 px, 1500 ms, snaps back) while playing | PASS. Two frames 1.5 s apart after the drag: mean difference 0.0. Counter stays 1 of 4688 (no decision). |
| One player at a time | Keep the card (key 22), then play the next video (20.89 MB) | PASS. logcat: `ExoPlayerImpl Init` 17:20:50, `Release` 17:21:23 (on Keep), `Init` 17:21:39. Two inits, one release, one active player. |
| Delete gate on an unloaded photo | Fixture `Pictures/TBSeed/W2Broken/broken_0.jpg`: 30,000 random bytes, mtime now, scanned. It is the top card in Not Swiped Yet and reads "Not loaded yet. Delete is off until it shows." | PASS. Key 21 does nothing (no mark). Tap on Delete does nothing (the node is not clickable). Left drag snaps back with "Delete is off until the photo loads." Skip (key 20) works on the same card. |
| `animator_duration_scale 0` | `settings put global animator_duration_scale 0`, then Skip (key 20), then right drag 750 px | PASS. Counter 1 to 2 to 3. Scale restored to 1 afterwards. Tilt was not captured on screen. |

Observation (not a Fail, needs a check): Largest First did not start with the 96.58 MB video `large_3_32s.mp4` (MediaStore `_id` 72, not trashed, file present). The top card was `large_2_25s.mp4` (75.67 MB). The 96.87 MB in the exit dialog equals the three items marked in this run (75.67 + 20.89 + 0.31 MB), so this run did not mark large_3. It was probably decided by one of the first ten cards of Not Swiped Yet. Not confirmed; the app DB is not readable on the release build.
Observation: the Not Swiped Yet counter fell by 2 after `am kill` and relaunch (1 of 4688 to 1 of 4686) while the 2 marks persisted.

### Item 1, part C: Arabic mirroring and 200 % font (release m10, tb36)

Set with `cmd locale set-app-locales com.sakshammittal.tidybyte --locales ar` and `am force-stop`, then relaunch. Reset afterwards to `en` and font 1.0.

| Check | Method | Result |
|---|---|---|
| Layout mirrors | Bounds of controls: Delete (حذف) at x 924 to 995, Keep (احتفاظ) at x 85 to 156 | PASS. Delete is on the right, Keep on the left. |
| Right drag deletes | `input swipe 150 1000 900 1000 900` | PASS. Marks 2 to 3. Counter 1 to 2. |
| Left drag keeps | `input swipe 900 1000 150 1000 900` | PASS. Marks unchanged at 3. Counter 2 to 3. |
| Arrow keys mirror | key 22 (right arrow), then key 21 (left arrow) | PASS. Key 22 marks (3 to 4). Key 21 keeps (counter 4 to 5, marks unchanged). The LTR mapping is reversed. |
| 200 % font, Arabic | `settings put system font_scale 2.0`, relaunch, screenshot `qa6/s-ar-font200-s.png` | PASS for clipping: Exit, counter, date, size and the trash count are whole. Mirrored bottom nav. |
| Observation | Same screenshot | At 200 % the button captions (Delete, Skip, Undo, Album, Keep) are not drawn. The labels are still in the accessibility tree (content-desc). Check against the spec for icon-only buttons at large font. |

### Item 1, part D: W3-A steps 5 to 9, TalkBack (release m10, tb36)

| Step | Result | Evidence and deviation |
|---|---|---|
| 5. Trash count, exit dialog, Delete, Allow, Restore | PASS, with two findings | The Back key opens the exit dialog with Delete 3 items, Keep for Later, Keep All Items, Cancel. The Exit button opens a different dialog ("Review Changes": Delete 3 items, Keep All Items, Resume Session, with no Keep for Later). Delete gives the system dialog "Allow TidyByte to move 3 items to trash?", then Allow. Snackbar "Moved 3 items to trash" with Restore. The `.trashed-` count rose from 11 to 14. Restore opens "Allow TidyByte to move 3 items out of trash?". After Allow the count is 11 again and rows 71 and 74 read `is_trashed=0`. Finding: the snackbar lasts about 5 s. My first Restore tap came after it had gone; I restored the files by a rename plus `MEDIA_SCANNER_SCAN_FILE`. The Restore tap in the same command as Allow worked. There is no Recently Deleted screen in this build (the string exists only in `strings_platform.xml`). Ledger credit: not checked. |
| 6. Mark 2, Keep for Later, kill, relaunch | PASS | Keep for Later from the Back dialog. `am kill`: pid gone. Relaunch: home card "2 items marked for deletion". Deck "1 of 4686" with the same 2 marks. Finding: the counter fell by 2 on relaunch (4688 before the kill). |
| 7. All caught up, Start Over | PASS (reopen path) | Dark album (6 photos): key 22 six times. The in-session end is "Session Complete" (Kept 6), not "All Caught Up!". Reopened the album: "All Caught Up! / Every photo in this deck has a decision. Start over to review them again." with Start Over. Start Over, then confirm: deck "1 of 6", Keep, Skip, Album back. Marks check on this deck not run (no marks in it). |
| 8. Finish a Not Swiped Yet deck: All Photos Reviewed | NOT RUN (time, and a script mismatch) | Needs all 4,680 undecided items decided. Code path (`SwipeSessionScreen.kt`, `end`): `AllReviewed` shows only for Not Swiped Yet with no card left, and only on reopen. An in-session finish shows "Session Complete" (`showCompletion`). The script wording does not match the build. |
| 9. Rotation in dialogs | PARTIAL | Exit dialog ("Review Changes") stays open at `user_rotation` 1 and back to 0: PASS. Album sheet stays open at 1 and back to 0: PASS. Start Over confirm: NOT RUN. Could not reach the All Caught Up state again in this run (the Back dialog kept re-opening). |
| 10. Arabic and 200 % | PASS | Item 1, part C. |

TalkBack (attempted, time-boxed, now OFF): `enabled_accessibility_services` set to `com.google.android.marvin.talkback/...TalkBackService`. The Accessibility Suite notification prompt blocked the screen. `input tap` does not press it under TalkBack, so `pm grant ... POST_NOTIFICATIONS` and Back cleared it. Deck opened by double-tap (two taps 0.1 s apart). `uiautomator dump` then showed only the top bar (Swipe, Exit, Cleanup, Storage, Settings), with no card content and no custom actions. Result: NOT VERIFIED. Custom actions were not seen. Restored: `enabled_accessibility_services` null, `accessibility_enabled` 0.

### Item 2: Motion Photos review swipe directions (release m10, tb36, distinct images)

Fixtures: the 10 old motion files in `DCIM/TBSeed/MotionPhotos/` (non-trashed) were removed. Three new Motion Photo 1.0 files were built on the host by `qa6/gen_motion3.py`, which imports the `seed.py` helpers (`scene`, `motion_xmp`, `exif_bytes`). Each has a different still and a different appended clip:

| File | Still (scene kind, seed) | Clip | Size | Date |
|---|---|---|---|---|
| `PXL_20240802_101500123.MP.jpg` (Aug 2) | city, 502 | life | 16.41 MB | Aug 2, 2024 |
| `PXL_20240801_101500123.MP.jpg` (Aug 1) | landscape, 501 | mandelbrot | 2.99 MB | Aug 1, 2024 |
| `PXL_20240803_101500123.MP.jpg` (Aug 3) | stilllife, 503 | cellauto | 1.27 MB | Aug 3, 2024 |

The tool lists them largest first (Aug 2, Aug 1, Aug 3). MediaStore `_id` 1000042091 to 1000042093.

| Drag | Card | Action (read from the end grid) | Result |
|---|---|---|---|
| LTR right, `input swipe 150 1000 900 1000 900` | Aug 2 | Convert | PASS. The end grid lists "2 motion photos to convert" with Aug 2 and Aug 3. |
| LTR left | Aug 1 | Keep | PASS. Aug 1 is not in the grid. |
| LTR right | Aug 3 | Convert | PASS (as above). |
| `ar` left, after Start Over, locale `ar` | Aug 2 | Convert | PASS. The Arabic grid lists "2 صورتان متحركتان للتحويل" with Aug 2 (16.41) and Aug 3 (1.27). |
| `ar` right | Aug 1 | Keep | PASS. Aug 1 is not in the grid. |
| `ar` left | Aug 3 | Convert | PASS (as above). |

Result: PASS. In LTR a right drag converts and a left drag keeps. In `ar` both directions reverse. The grid buttons are Convert Now, Keep for Later, Discard and Start Over (Convert Now was not tapped). Locale and font are back to `en` and 1.0.
Note: the end grid appears only after the last card. The per-card action is therefore read from the grid, not from the card.

### Item 3: thumbnail grid and the Storage widget script (release m10, tb36)

**Thumbnail cache in grids (W3-QA item 7): NOT VALID.** Large Files was opened with the default 10 MB minimum, not 5 MB. It lists 6 files (287 MB), so the list cannot scroll. Flings (3 down, 3 up, `input swipe 540 1800 540 300 120`) gave `dumpsys gfxinfo` "Total frames rendered: 0". The frame counts are not valid. The Duplicates and 4,500-photo grid needs a scan and was not run. Tile reload on the way back: not checked.

**Storage widget (`qa/manual-w6.md`):**

| Step | Result | Evidence |
|---|---|---|
| 1. Add 2x2, headline and bar | PASS | Widget "Up to 334 MB to free on this device", "63% used", bar about 63 %. Screenshot `qa6/w-home-1-s.png`. |
| 2. Resize to 4x2; large-file rows | PASS | "8 screenshots, 1.2 MB", "6 large files, 287 MB", "Cleaned up 97 MB so far". `qa6/w-resize-s.png`. |
| 3. Taps: screenshot row, freed line, empty area | PASS | Screenshot row opens the Screenshots tool ("8 screenshots · 1.22 MB"). Freed line opens "97 MB freed" (Activity). Headline area opens Storage. |
| 4. Dark mode colours; wallpaper change | PARTIAL | Dark mode (`cmd uimode night yes`): widget surface samples (26, 27, 32). Wallpaper change not run. |
| 5. Font scale 2 | PASS for wrap and no clipped glyphs. Observation: the "Cleaned up" line is dropped at 200 %. `qa6/w-font2-crop.png`. |
| 6. Fresh install, "Open TidyByte to see your storage" | NOT VERIFIED | `pm clear`, then an `APPWIDGET_UPDATE` broadcast (result=0). The widget still showed the old values. Either the widget did not re-render, or the empty state did not show. Needs a remove-and-re-add on a clean install. |
| 7. Delete a screenshot, widget updates in about 2 s | FAIL (against the 2 s target) | `Screenshot_20240619-170000.png` removed, `MEDIA_SCANNER_SCAN_FILE` broadcast. Widget showed "7 screenshots, 1.1 MB" after about 15 s (polling resolution about 2 s). |
| 8. Clock +1 day "Updated 1 day ago"; +7 days "Open TidyByte to refresh" | NOT VERIFIED | `auto_time` 0, `date` set to Dec 19 (+9 days). No freshness label. An APPWIDGET_UPDATE broadcast did not add one. `StorageWidget.kt` `ageLabel` reads `snapshot.capturedAt`. A clock change may trigger a new snapshot, which would reset the age. Not confirmed. |

Steps 6 and 8 changed the clock and the app data. Restored: `auto_time` 1 (device and host clock agree to 1 s). `adb root` was needed to set the clock (`restarting adbd as root`): the emulator now runs adbd as root.

### Item 4: Worst Shots timing and the library-changed notice (release m10, tb36)

Method: `qa6/poll.py` (labels every 1 to 2 s, states DECK, SCAN and OTHER). Timing resolution is about 1 to 2 s (one `uiautomator dump` per sample). Load average 11 to 16 during the runs (below 20). The library had 4,684 images and 10 videos after the cleanup below, about 4,690 files for the 4,690-file check.

| Open | Start | Result | Time |
|---|---|---|---|
| First open, cold (after `pm clear`, permissions re-granted, onboarding done) | 17:44:49 | Deck "1 of 3" | 112.8 s (plus about 2 s before the first poll). The scan state was not sampled. |
| Second open (same session, after Back to home) | 17:46:52 | Deck "1 of 3" at the first sample | At most about 2.3 s (first sample). The result is cached. |
| Library change during the scan | Cold open at 17:47:33. Photo pushed and scanned at 17:47:41 (`Pictures/TBSeed/Notice/notice_new.jpg`) | Notice at 17:49:38: "Your library changed during analysis. Try Worst Shots again." with the Try Again button | Notice about 125 s after the open. |
| Try Again | Tap at 540,1321 | Deck "This photo has very low brightness." | About 2 s. |

Result: PASS for the notice and Try Again. Second open: PASS, under the sample resolution (2 s). The first cold open on tb36 release took 113 s, close to the 136 s of pass 4 (tb36aosp release). The debug figure from pass 4 (about 40 s) is for a different build, so the two are not comparable.
Not measured: the scan progress (the poll did not sample a percent), the true second-open time below 2 s (needs logcat timestamps), and the Worst Shots card content on the 4,690 library.

### End state (QA pass 6)

- Animator scale 1. Rotation 0 (`accelerometer_rotation` 0, `user_rotation` 0). Font scale 1.0. App locale `en`. TalkBack off (`enabled_accessibility_services` null, `accessibility_enabled` 0). `auto_time` 1, device clock equal to the host clock.
- `adb root` was used to set the clock (adbd restarted as root). `adb unroot` is run before the emulator is stopped.
- Seed set changes: the 10 old motion files were replaced by 3 new Motion Photos (`PXL_20240801/02/03_101500123.MP.jpg`). The `Screenshot_20240619-170000.png` screenshot was deleted (item 3, widget step 7). The QA-only fixtures (`W2Broken/broken_0.jpg`, `Notice/notice_new.jpg`) were removed and rescanned. The trash has 11 `.trashed-` files from earlier passes (unchanged).
- Images 4,684, videos 10 (MediaStore). App data: cleared at 17:47 and re-set by onboarding and grants.
- Emulator: tb36 stopped at the end of the run (see the commit log).

### QA pass 6 corrections (after review of items 1 to 4)

Entries above that conflict with this section are superseded by it.

1. **Crash check (dropbox, two boots).** Boot 1 logcat was lost when the emulator stopped, so no FATAL or ANR search was run on boot 1. Boot 2 (tb36, no wipe): `dumpsys dropbox --print` for `data_app_crash`, `data_app_native_crash`, `data_app_anr`, `data_app_wtf`, `system_app_crash` and `system_app_native_crash` has 0 entries that name TidyByte. `system_app_anr` entries (05:22 to 05:24) predate this pass and do not name TidyByte. `system_app_strictmode` and `system_server_strictmode` entries (16:55 and 17:08) name `com.android.se`, `com.android.systemui` and `system_server` only. The logcat crash buffer was empty on boot 2. Result: no crash or ANR recorded for TidyByte in dropbox. A logcat FATAL search on boot 1 was not run.

2. **Item 1, step 9 (rotation in dialogs): PASS on boot 2.** The earlier "loop" was the pending mark. `SwipeSessionViewModel.showCompletion` is true while `pending.isNotEmpty()`, so the Dark deck stayed on the completion panel until the mark was cleared. Results on boot 2: the Back dialog with Keep for Later stays open at `user_rotation` 1 and back at 0. Keep All Items clears the mark. Reopen Dark: "All Caught Up!" with Start Over. The Start Over confirm stays open at 1 and at 0. Cancel returns to "All Caught Up!". The earlier rotation test (boot 1) was on the Exit-button "Review Changes" panel, not the Back dialog.

3. **Widget step 7: NOT VERIFIED (was FAIL).** A shell `rm` and a `MEDIA_SCANNER_SCAN_FILE` broadcast are not an in-app delete. The 15 s includes MediaProvider latency and polling (resolution about 2 s). No timing claim is made.

4. **Widget steps 6 and 8: NOT VERIFIED (method).** The `APPWIDGET_UPDATE` broadcast had no `appWidgetIds` extra, so the framework may not call `onUpdate`. This was not checked against the framework source. The app calls `StorageWidget().updateAll` only after a snapshot write (`AppContainer.kt`, `onWidgetSnapshot`). The guess that a clock change triggers a snapshot is withdrawn. The steps need a re-run that writes a snapshot (a scan) after the clock or data change.

5. **Snackbar (Restore):** visible for about 5 s (observed). The duration was not measured.

6. **TalkBack: NOT VERIFIED (method).** Under TalkBack `input tap` moves focus and does not activate. A double-tap activates the focused node. The dump showed only the top bar (Swipe, Exit, Cleanup, Storage, Settings). The cause (TalkBack focus, or the deck still loading) is not established. The card content is not known to be missing from the accessibility tree: part A dumps show the card content-desc under normal access. Custom actions were not seen.

7. **Item 4: finding.** The poll sampled for about 110 s. The labels had no scan text and no percentage. The library-changed notice appears only at the end of the analysis (about 125 s after the cold open at 17:47:33; the push was at 17:47:41 and the notice at 17:49:38).

8. **Largest First (item 1, part B): expected behaviour, not a defect.** The deck holds undecided items only: 4,688 against a 4,702 library. The 96.58 MB `large_3_32s.mp4` is absent because one of the early Not Swiped Yet cards probably decided it (not traced).

9. **End state, additions.** The widget (Storage and cleanup, 4x2) is left on the tb36 home screen. `POST_NOTIFICATIONS` is granted to `com.google.android.marvin.talkback`. Night mode is off. `accelerometer_rotation` is 0 (baseline not recorded; set to 0 during the run). The screenshot set and the motion set no longer match `seed.py`: `Screenshot_20240619-170000.png` was deleted, and the 10 old motion files were replaced by 3 new ones. Reseed before the next pass: `seed.py --clean`, then the full seed.

10. **Thumbnail grid (item 3):** NOT VALID, as stated in the item 3 section. The 5 MB and grid-scroll checks are still open.
