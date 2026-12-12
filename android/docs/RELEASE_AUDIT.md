# Release audit (AND-48, SAFE-12)

This audit covers the merged manifest and the runtime classpath of the `standard` flavor, release build type. It records what each check found and the reason for each permission.

- Build: `./gradlew :app:assembleStandardRelease`, unsigned in CI, signed with the upload key locally.
- Verified by: `scripts/check-manifest.sh --apk <apk> --deps <file>` and `scripts/check-boundary.sh --apk <apk>`.
- Re-run both after any change to a manifest, a library, or a permission.
- The merge report names the library for each merged element: `app/build/outputs/logs/manifest-merger-standard-release-report.txt`.

## Result

| Rule | Result |
|---|---|
| No `android.permission.INTERNET` (SAFE-12) | Pass. `aapt2 dump permissions` lists no INTERNET line. |
| Only Play Billing on `standardReleaseRuntimeClasspath` | Pass. The dependency report has `com.android.billingclient:billing-ktx` (the Buy Me a Coffee tips) and no other billing artifact. |
| ML Kit datatransport backend not registered | Pass. The merged manifest has no `backend:com.google.android.datatransport.cct` meta-data. See note N1. |
| `allowBackup` is false | Pass. `allowBackup="false"` and `fullBackupContent="false"`. No backup of the database. |
| Exported components of this app | Pass. `MainActivity` only. |
| Exported library components | Pass. Four, each guarded by a system or signature permission. See the table below. |
| ML Kit telemetry `log` call | Static pass for ML Kit classes. No ML Kit class calls `TelemetryLoggingClient.log`. Runtime not confirmed; the SP7b recheck is pending. See N3. |
| Every permission has a source and a reason | Partly. Each row names the source and the reason. Open: O1 (`FOREGROUND_SERVICE_DATA_SYNC`), O3 (`WAKE_LOCK`). Library reasons are not verified against code. |

## Permissions

Each row names the reason, the PRD section, and the story that needs it. The source column says whether the app or a library declares the permission.

| Permission | Source | Why it is needed | PRD, story | Status |
|---|---|---|---|---|
| `android.permission.READ_EXTERNAL_STORAGE` (max SDK 32) | App | Read the photo library on API 30 to 32. | PRD 1.4. AND-03, AND-06. | Keep |
| `android.permission.READ_MEDIA_IMAGES` | App | Read photos on API 33 and later. | PRD 1.4. AND-03, AND-06. | Keep |
| `android.permission.READ_MEDIA_VIDEO` | App | Read videos on API 33 and later. | PRD 1.4. AND-03, AND-06. | Keep |
| `android.permission.READ_MEDIA_VISUAL_USER_SELECTED` | App | Partial access on API 34 and later. The app works with the items the user selects. | PRD 1.4 (partial access). AND-06. | Keep |
| `android.permission.ACCESS_MEDIA_LOCATION` | App | Read the original bytes with GPS data, so the SHA-256 and the copy keep the location. | PRD 1.4. AND-03, AND-35 (compression). | Keep |
| `android.permission.MANAGE_MEDIA` | App | Optional. Removes the system dialog for trash, restore and move batches. The app asks for it and explains it first. | PRD 1.4 (write consent). AND-04, AND-05, AND-06. | Keep (optional at run time) |
| `android.permission.POST_NOTIFICATIONS` | App | Weekly cleanup reminder. Requested only when the user turns reminders on. | PRD 1.4, 6.3. AND-40, AND-41. | Keep |
| `android.permission.FOREGROUND_SERVICE` | App | Run the compression job as a foreground service. | PRD 1.4, 3.3. AND-33. | Keep |
| `android.permission.FOREGROUND_SERVICE_MEDIA_PROCESSING` | App | The foreground service type for compression. | PRD 1.4. AND-33. SP10 is pending. | Keep. Re-check after SP10. |
| `android.permission.FOREGROUND_SERVICE_DATA_SYNC` | App | Listed in the PRD only as the fallback if SP10 fails on `mediaProcessing`. | PRD 1.4. SP10 (pending). | Open. See O1. |
| `android.permission.WAKE_LOCK` | Library (`androidx.media3:media3-exoplayer`) | ExoPlayer declares it. The app does not call `setWakeMode`, so app code does not request the lock. | Not checked | Keep (library). See O3. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | Library (`androidx.work:work-runtime`) | WorkManager reschedules its jobs after a reboot. | Not checked | Keep (library) |
| `com.android.vending.BILLING` | Library (`com.android.billingclient:billing`) | Buy the three consumable Buy Me a Coffee tips through Google Play. Billing talks to the Play Store app, so the app still has no INTERNET permission. | Settings, Buy Me a Coffee. | Keep (library) |
| `com.sakshammittal.tidybyte.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Library (AndroidX core) | Signature permission that protects receivers registered at run time. The app does not request it. | Internal. | Keep (library) |

The app declares none of the library permissions in its own `AndroidManifest.xml`. They come in through the merge. The merge report names the library for each one. For `FOREGROUND_SERVICE_DATA_SYNC`, the report names no library, so the app declares it.

## Exported components

| Component | Owner | `exported` | Guard | Why |
|---|---|---|---|---|
| `app.MainActivity` | App | true | none | The launcher and the `tidybyte://` deep links (PRD 1.6, 7). |
| `StorageWidgetReceiver` | App | false | none | The system sends the widget update broadcasts. Not exported. See N2. |
| `GlanceRemoteViewsService` | Library (Glance) | true | `BIND_REMOTEVIEWS` | The widget collection service. The launcher is expected to bind it. Not verified on device. |
| `SystemJobService` | Library (WorkManager) | true | `BIND_JOB_SERVICE` | The system binds it for scheduled jobs. |
| `DiagnosticsReceiver` | Library (WorkManager) | true | `DUMP` | Answers `adb shell` diagnostic requests. |
| `ProfileInstallReceiver` | Library (ProfileInstaller) | true | `DUMP` | Installs the baseline profile from `adb`. |

The `DUMP` permission is a signature or privileged permission. Other apps cannot hold it.

## Network and data

- No `INTERNET` permission in the `standard` flavor (SAFE-12).
- The R8 rules in `app/proguard-rules.pro` (SP7b) target the ML Kit telemetry calls. `scripts/check-r8-rules.sh` checks that the rule names match the build. It does not prove that no telemetry is sent. The static check above shows that no ML Kit class calls `TelemetryLoggingClient.log`. The runtime check is the SP7b recheck on the plain release build.
- `com.google.android.datatransport:transport-backend-cct:2.3.3` is on the runtime classpath. Its manifest registration is removed in the merged manifest, so the backend is not discovered. R8 keeps the class in the dex.

## Open items

- **O1. `FOREGROUND_SERVICE_DATA_SYNC`.** The app declares this permission and the `dataSync` service type. PRD 1.4 allows it only if SP10 needs the fallback, and SP10 is pending. CR for the manifest owner: remove `FOREGROUND_SERVICE_DATA_SYNC` from `app/src/main/AndroidManifest.xml`, and change the `SystemForegroundService` type to `mediaProcessing` only, unless SP10 selects `dataSync`. The manifest is outside this task's owned paths, so this change is not made here.
- **N1. CCT class in the dex.** The class stays in the release dex. Only the registration is removed. Removing the class needs a dependency change. That is an owner decision.
- **N2. Widget receiver is not exported.** The brief expected the widget receiver in the exported list. It is `exported="false"`, which is stricter. The launcher is expected to deliver the widget broadcasts. Not verified on device. Confirm in manual QA.
- **N3. Play services client from ML Kit classes.** The release dex creates the Play services telemetry client (`common.internal.service.zao`) in `zztd.b` (ML Kit text common) and in `OptionalModuleUtils` (ML Kit common). Neither class calls its `log` method in the dex. The SP7b note says no ML Kit class creates the client. This build does not match that note. Correct the SP7b text in `docs/SPIKES.md`, and run the SP7b recheck. The reachability of these constructors was not traced.
- **O2. Signing certificate subject.** The `upload` certificate subject does not name TidyByte. Check the subject before the first Play upload. The subject text is not recorded here.
- **O3. `WAKE_LOCK`.** Declared by `media3-exoplayer`. The app does not set a wake mode. Check whether the permission can be removed from the merged manifest without a library change. Not checked.
