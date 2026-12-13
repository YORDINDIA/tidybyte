# TidyByte for Android: Product Requirements

This is the feature spec for the Android app. It tells what the app does and how it behaves. It names platform APIs only where an API sets the behaviour. Sources: the shipped iOS app in `ios/Tidybyte/` and the approved build plan (2026-12-04). When this spec and the plan do not agree, the plan wins.

**Conventions**

- iOS citations use the form `path:line`. A path is relative to `ios/Tidybyte/`. A path that starts with `ios/` is relative to the repository root.
- A bare `:line` refers to the last full path before it in the same bullet, table row or list. A section or table can also name a default file for its bare references.
- `AND-xx` is a story in `android/FEATURE_TRACKER.md`. `SAFE-xx` is a safety test in §12. `SP1` to `SP13` are the contract spikes below.
- The terms "trash" and "Recently deleted" refer to the MediaStore trash.

## Locked decisions

1. **Stack.** Kotlin and Jetpack Compose, native. The app is in `android/` and builds on its own. One `:app` module, root package `com.sakshammittal.tidybyte`. Dependency injection is manual, through `AppContainer`.
2. **Parity.** Full iOS feature parity before the first release. The parity table in `android/FEATURE_TRACKER.md` is the parity list.
3. **Libraries.** AndroidX plus on-device Google libraries. No analytics, ads, accounts or third-party SDKs in the app.
   - AndroidX: Compose, Material 3, Navigation 3, Room, DataStore, WorkManager, Glance, Media3 (ExoPlayer, Transformer), heifwriter, exifinterface, appcompat (per-app language), browser (`google` flavor only).
   - ML Kit bundled models: text recognition (Latin), image labeling, face detection. Both flavors.
   - LiteRT runtime with the MobileNet-V3-small image embedder model (Apache-2.0, about 4 MB). Both flavors.
   - kotlinx-serialization-json and kotlinx-coroutines. Both flavors.
   - Play In-App Review. Both flavors. It does nothing when the Play Store is not installed.
   - play-services-auth (`AuthorizationClient`). `google` flavor only.
4. **Albums.** "Add to album" moves the file to `Pictures/<Album>/`. The move is an update to `RELATIVE_PATH`.
   - Moves are queued in Room and applied at session end, behind one `createWriteRequest` consent dialog for each chunk of 2000.
   - There is no dialog when `MANAGE_MEDIA` and `ACCESS_MEDIA_LOCATION` are granted.
   - Undo before apply removes the queued move. Undo after apply is a reverse move.
   - "Not in Any Album" means the file is in a default folder (§1.3).
   - If SP3 shows that moves fail, the fallback is copy-then-trash.
5. **Design: "Google Android design".**
   - Material 3 with `MaterialExpressiveTheme`.
   - Dynamic color on API 31+. The fallback color scheme is generated from #0A84FF.
   - Material Symbols Rounded, as vector drawables. The system font.
   - Fixed semantic colors. They do not follow dynamic color: keep #1E7B34, delete #C4302B, action and album #0060C8.
   - The iOS swipe motion constants become Compose springs (§2.3).
6. **Deletes.** Every delete goes to the MediaStore trash through `createTrashRequest`, in chunks of 2000. Restore uses `createTrashRequest(false)`. The app never calls `ContentResolver.delete`, `createDeleteRequest` or `File.delete` on user media (SAFE-04).
7. **SDK levels.** minSdk 30, targetSdk 36, compileSdk 37.1. Application ID `com.sakshammittal.tidybyte`.
8. **Languages.** 21, from `Resources/Localizable.xcstrings`: ar, bn, de, en, es, fr, gu, he, hi, it, ja, kn, ko, ml, mr, pa, pt-BR, ru, ta, te, zh-Hans. Arabic and Hebrew are RTL. The resource folders for the three special cases are `values-iw`, `values-b+zh+Hans` and `values-pt-rBR`.
9. **Flavors and network.**
   - `standard` is the release build. Its merged manifest has no `INTERNET` permission.
   - `google` adds `INTERNET` and the Google Photos source (§8). Its build fails unless `GOOGLE_OAUTH_CLIENT_ID` is set.
   - Both flavors remove the ML Kit `datatransport` CCT backend, because ML Kit sends usage metrics through it.
   - The iOS client ID is empty today, so `standard` ships.

> **Implementation status (`android/`):** Not started. When a story ships, add a status note under the section it changes, in this form: `> **Status note (AND-xx):** what shipped, and what differs from this spec.`

## Chosen values

These values close the open decisions D1 to D6 of the port research.

| ID | Decision | Chosen value |
|---|---|---|
| D1 | Visual similarity | LiteRT runtime with the MobileNet-V3-small image embedder. Compare L2-normalized embeddings by cosine similarity. An 8x8 aHash prefilter runs first (Hamming distance 12 or less). A dHash confirms burst fallback groups. SP8 result: `litert` 1.4.2, cosine 0.94 or more for duplicates and 0.90 or more for similar, on synthetic fixtures. AND-49 recalibrates on real libraries. The dHash-only fallback uses Hamming distance 10 or less. |
| D2 | Google OAuth | play-services-auth `AuthorizationClient`. `google` flavor only. |
| D3 | Review prompt | Play In-App Review. The fallback is a `market://details?id=com.sakshammittal.tidybyte` link, with an https Play Store link when no store app opens it. |
| D4 | OCR scripts | Latin only, bundled model. |
| D5 | Video codec | HEVC when the device has an HEVC encoder. Else H.264 (AVC). Encoder fallback is on. Audio is passed through. |
| D6 | Photo output | HEIF through heifwriter when an HEIC or HEVC encoder exists. Else JPEG. |

## Contract spikes

Each spike is an instrumented test in `androidTest/.../spike/`. A spike result can change a contract. Do not rely on a behaviour in code before its spike passes. The results go into `android/AGENTS.md`.

| ID | Check | Pass result | If it fails | Runs in |
|---|---|---|---|---|
| SP1 | Trash. A request for more than 2000 URIs throws. `RESULT_OK` and cancel behave as documented. `DATE_EXPIRES` is about 30 days. Restore with `createTrashRequest(false)` works. Record whether the app can see trashed rows it does not own (`MATCH_ONLY`). | All hold. | If non-owned trashed rows are not visible, the Recently deleted screen uses the `trashed_item` table (§4.2). If expiry is not 30 days, change every "30 days" string. | Wave 0 |
| SP2 | `MANAGE_MEDIA` with `READ_MEDIA_*` only. | `canManageMedia` is true. Trash and write requests return `RESULT_OK` with no dialog. | Keep the per-chunk dialogs. Do not offer the `MANAGE_MEDIA` screen where it does not work. | Wave 0 |
| SP3 | Move. A `RELATIVE_PATH` update to `Pictures/<Album>/` on a non-owned image and a non-owned video, on API 30 and 36. | The update returns 1. The file is in the new folder. `_ID` is unchanged. | Copy into `Pictures/<Album>/` as an owned row, then trash the original in the same batch, through the compression journal. | Wave 0 |
| SP4 | ID stability. Save keys and fingerprints for 100 items. Reboot. Then clear the MediaProvider data. | Keys survive the reboot. After the reset, the fingerprint re-map finds all 100. | The re-map in §1.1 is required, not only a guard. | QA, Wave 1 |
| SP5 | Change detection. Add, rename and delete files. | The observer fires. The generation query finds the add and the rename. The ID-set comparison finds the delete. | Do a full resync on every change. | QA, Wave 1 |
| SP6 | Performance with 25,000 items. | First swipe card in under 2 s. Full query in under 1.5 s. Warm thumbnail p95 under 30 ms. | Fix before feature waves rely on it. Thumbnail fallback: `ImageDecoder` for photos, `MediaMetadataRetriever` for videos. | QA, Wave 1 |
| SP7 | No network. | The merged `standard` manifest has no `INTERNET` and no `CctBackendFactory`. ML Kit works on an AOSP image without Play services. `TrafficStats` shows 0 bytes. | Ship `standard` only. Drop an ML Kit feature that does not work without Play services. | Wave 0 |
| SP8 | LiteRT embedder. Choose the LiteRT artifact that has no transitive dependency on `datatransport`. | APK size acceptable, 16 KB page alignment, under 10 ms per image, and a clean split of near-duplicates from distinct photos on the fixtures. The result sets the thresholds. | Use dHash only (D1). | Wave 0 |
| SP9 | HEIC output. Write a 4000x3000 image at quality 80 with EXIF. | It decodes. The EXIF date and GPS read back. It takes under 5 s. | JPEG (D6). | QA, Wave 4 |
| SP10 | Media3 Transformer. Compress a 1080p 30 s clip to 720p in a worker with the media-processing service type, on API 34 and 36. | Progress updates. The output plays. `dumpsys` shows the `mediaProcessing` service type on both levels. | Drive Transformer from a thread with a Looper. If `mediaProcessing` fails on API 34, use `dataSync` on API 34 and below. | QA, Wave 4 |
| SP11 | Motion Photo. Detect and parse Pixel and Samsung samples with Media3 `MotionPhotoMetadata`. | Both parse. ExoPlayer shows a video track. The stripped file is the original size minus the video length, and has no video track. | JPEG marker walk: the still ends at the first EOI after the primary SOS. For a Samsung `SEFH`/`SEFT` trailer, cut before the trailer. | QA, Wave 5 |
| SP12 | Languages on API 30 and 36, from an AppCompat Compose activity. Switch to `ar`, `iw`, `zh-Hans` and `pt-BR`. | Strings are correct. `ar` and `iw` use the RTL layout. A zh-CN system locale picks `b+zh+Hans`. | Offer the in-app language picker on API 33+ only. Use the system setting on API 30-32. | Wave 0 |
| SP13 | XMP write. `ExifInterface` writes `TAG_XMP` into a JPEG and keeps the other EXIF tags. | Both hold. | Rewrite the XMP segment by hand. | QA, Wave 5 |

---

## 1. Platform model

### 1.1 Asset key and fingerprint

- The asset key is the String `"<volume>:<_ID>"`, from `VOLUME_NAME` and `_ID`. It replaces the iOS `localIdentifier` in every store.
- Reads use `MediaStore.Files.getContentUri(volume)`. The item URI for consent requests is the Images or Video collection URI with the `_ID` (`MediaStore.Images.Media.getContentUri(volume)`, `MediaStore.Video.Media.getContentUri(volume)`): `create*Request` rejects Files URIs.
- The table `asset_fingerprint(assetKey PK, sizeBytes, dateTakenMs, displayName, mimeType)` stores a fingerprint for each key that a store holds.
- Every trash and every move reads the row again just before it runs, and compares the fingerprint. When a key's fingerprint does not match:
  - drop its mark (or its tool selection, or its queued move);
  - do not send it;
  - do not credit it;
  - show one notice for the batch: "N items changed since you marked them and were not deleted." (draft copy). For moves, the notice says "moved" in place of "deleted".
  - SAFE-07 and SAFE-14 test this.
- At process start, compare `MediaStore.getVersion(volume)` with the saved value. When it changed, re-map all stored keys by fingerprint and drop the rows that do not match. "Not Swiped Yet" history therefore survives a MediaStore rebuild. SP4 decides whether this re-map is needed.
- The Room database is excluded from Auto Backup and device transfer. Old keys must never be restored onto a different library.

### 1.2 Library query

**Source.** `MediaStore.Files`, rows with `MEDIA_TYPE` image or video, `IS_PENDING=0`, and not trashed. Normal queries do not return trashed rows.

**Columns.** `_ID`, `VOLUME_NAME`, `DISPLAY_NAME`, `RELATIVE_PATH`, `BUCKET_ID`, `BUCKET_DISPLAY_NAME`, `MIME_TYPE`, `SIZE`, `WIDTH`, `HEIGHT`, `ORIENTATION`, `DURATION`, `DATE_TAKEN`, `IS_FAVORITE`.

**Dates.** If `DATE_TAKEN` is null, use `DATE_MODIFIED`. "Has a date" means `DATE_TAKEN` is not null.

**Change epoch.** `MediaStore.getGeneration(volume)`. This replaces the iOS `ScanResults` epoch (`Features/Cleanup/CleanupTool.swift:226`).

**Unknown size.** `SIZE` is null.
- Largest First sorts these items last (`Features/Swipe/SwipeSessionViewModel.swift:536-538`).
- A storage total that includes an item of unknown size is 0 (`Services/PhotoLibraryService.swift:1256-1259`). The UI shows the text "Size unknown", not "0 bytes" (§4.1, SAFE-19).

### 1.3 Detection rules

These rules are frozen in `core.media` and unit-tested in `DetectionRulesTest`.

| Concept | iOS source | Android rule |
|---|---|---|
| Screenshot | PHAsset subtype | `RELATIVE_PATH` contains `Screenshots/`, or `DISPLAY_NAME` starts with `Screenshot_`. Case-insensitive. |
| Screen recording | `RPREPLAY_FINAL*.MP4` (`Services/PhotoLibraryService.swift:356-359`) | A video that matches the iOS rule, or where `(?i)screen[ _-]?record` matches `RELATIVE_PATH` or `DISPLAY_NAME`. Calibrate on OEM devices. |
| Favorite | `isFavorite` | `IS_FAVORITE=1` |
| Origin | `detectOrigin` (`Services/PhotoLibraryService.swift:1329-1355`); prefixes (`Services/SavedFromAppMarkers.swift:50`), substrings (:65), `-WA` followed by a digit | Same filename markers. Also: `RELATIVE_PATH` under `DCIM/Camera/` means camera. `Android/media/<pkg>/` or a chat bucket (§3.2) means savedFromApp. The fallthrough is the same as iOS: images default to savedFromApp. |
| Burst | `burstIdentifier`, groups of 2 or more (`Services/PhotoLibraryService.swift:408-433`) | (1) Pixel and Xiaomi token `BURST(\d{8,})`: frames that share the digits form a group, and `_COVER` marks the OEM pick. (2) Samsung `^(\d{8}_\d{6})_\d{3}\.`: frames that share the base form a group. OEM groups need 2 or more frames. (3) Fallback: 3 or more consecutive photos in the same `BUCKET_ID`, with the same width and height, each 1 s or less after the previous one, confirmed by dHash. Never group by trailing digits alone. Calibrate. |
| Motion photo | Live Photo subtype | Candidate: a JPEG or HEIC whose name contains `.MP.` or starts with `MVIMG_`, or whose XMP has `MotionPhoto="1"` or `MicroVideo="1"`. Confirm with Media3 `MotionPhotoMetadata` (SP11). The storage dashboard uses the name rule only. |
| Portrait | depth-effect subtype | `DISPLAY_NAME` contains `PORTRAIT`. |
| Not in Any Album | `collectAssetsInUserAlbums` (`Services/PhotoLibraryService.swift:1399-1410`) | `RELATIVE_PATH` is one of the default folders: `DCIM/`, `DCIM/Camera/`, `DCIM/Screenshots/`, `Pictures/`, `Pictures/Screenshots/`, `Movies/`, `Download/`. Calibrate. |
| iCloud-only, Hidden, Cinematic, Spatial | various | Dropped (§10). |

### 1.4 Permissions

**Read access.**
- API 33+: `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO`.
- API 34+: also `READ_MEDIA_VISUAL_USER_SELECTED`, for partial access.
- API 30-32: `READ_EXTERNAL_STORAGE`, with `maxSdkVersion` 32.
- `ACCESS_MEDIA_LOCATION`, requested together with the read permissions. Without it, the bytes the app reads have no GPS data. That changes the SHA-256 and drops the location from compressed copies. Use `MediaStore.setRequireOriginal` when the app reads bytes.

**Write consent.**
- Without `MANAGE_MEDIA`, every trash, restore and move batch shows a system dialog. A batch of more than 2000 items shows one dialog for each chunk of 2000. API 30 has no `MANAGE_MEDIA`.
- `MANAGE_MEDIA` (API 31+) is optional. The app explains it and opens `Settings.ACTION_REQUEST_MANAGE_MEDIA`. Check it with `MediaStore.canManageMedia`.
- Dialog-free trash needs `MANAGE_MEDIA`. Dialog-free writes (moves, favorite and metadata updates) need `MANAGE_MEDIA` plus `ACCESS_MEDIA_LOCATION`. SP2 checks this with `READ_MEDIA_*` only.

**States.** `NotAsked`, `Denied`, `DeniedForever` (shows Open Settings), `Full`, `Partial` (API 34+ only). The iOS "Restricted" state is dropped. Check the state again on every resume.

**Partial access** works like iOS limited access (`Shared/Utilities/PhotoAccessRecovery.swift`, `Shared/Components/LimitedLibraryBanner.swift`):
- The banner shows first on Swipe home and on each tool. "Select more photos" runs the request again, which opens the system picker.
- With partial access and no selected items, the app opens the system picker once per launch (`App/RootView.swift`, `offerLimitedLibraryPickerIfNeeded`).
- No missing item counts as removed. `vanishedIds` is empty.
- The compression journal does not reconcile.
- `restoreSavedMarks` keeps marks for items it cannot see (`Features/Swipe/SwipeSessionViewModel.swift:380-404`).

**Other permissions.**
- `POST_NOTIFICATIONS` is requested only when the user turns on reminders.
- `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_MEDIA_PROCESSING`, for compression (§3.3). Add `FOREGROUND_SERVICE_DATA_SYNC` only if SP10 needs the `dataSync` fallback.

### 1.5 Persistence

Room v1 (`core/data/db/TidyDatabase.kt`). The schema is exported to `app/schemas/`. This table matches the frozen Wave 0 entities (AND-02) in `core/data/db/Entities.kt`; the entities are the source of truth. Room stores every enum by its constant name (TEXT), so a constant is never renamed. Every key column holds `<volume>:<_ID>` (§1.1).

| Table | Columns | iOS source |
|---|---|---|
| `swipe_record` | assetKey PK, decision {`Deleted`, `AddedToAlbum`, `Skipped`, `Kept`}, albumPath (null unless `AddedToAlbum`), swipedAt. One row per asset: a new swipe replaces the row. A mark writes no row. | `Models/SwipeRecord.swift`; upsert in `Features/Swipe/SwipeSessionViewModel.swift:952-990` |
| `swipe_deck_entry` | PK (deckKey, assetKey), index assetKey, index decision. decision {`Keep`, `Skip`, `Album`, `Marked`, `Convert`, `KeepMotion`}, decidedAt | `Models/SwipeDeckEntry.swift` |
| `pending_move` | assetKey PK, deckKey (null for an unsaved session; index), sessionId, fromRelativePath, toRelativePath, state {`Queued`, `Applied`, `Failed`} (index), createdAt, appliedAt (null until applied) | New. Write grants end with the Activity, so the queue must live in Room. `fromRelativePath` makes undo after apply possible. One row per asset: a new album choice replaces the row. |
| `asset_fingerprint` | assetKey PK, sizeBytes, dateTakenMs (nullable), displayName, mimeType | New (§1.1). |
| `trashed_item` | Not needed. SP1 showed that a `MATCH_ONLY` query lists the items the app trashed, in a fresh process (§4.2). | None. |
| `compression_record` | id PK (auto), originalKey (index), replacementKey (nullable), mediaType {`Video`, `Photo`, `MotionPhoto`, `Still`}, originalSizeBytes, compressedSizeBytes, preset, outcome {`Pending`, `Completed`, `Skipped`, `Failed`, `Kept`} (index), saveAttempted, deletesOriginal, compressedAt. Only `Completed` rows count as savings. A key dropped by a re-map stays as `dropped:<key>`. | `Models/CompressionRecord.swift`, `Shared/Utilities/CompressionJournal.swift` |
| `storage_snapshot` | day PK (`LocalDate.toEpochDay()` of capturedAt in the device zone at capture), capturedAt, usedBytes, totalBytes, photoBytes, videoBytes, screenshotBytes, motionPhotoBytes, otherBytes, reclaimableBytes | `Models/StorageSnapshot.swift` |
| `cleanup_activity` | id PK (auto), kind {`Swipe`, the 13 tools by name (`Duplicates` ... `PhotoCompression`, `MotionPhotos`), `Restored`}, itemCount, freedBytes, recordedAt (index). A `Restored` row has a negative itemCount and negative freedBytes (§4.2); callers pass positive amounts and the ledger negates them. | `Models/CleanupActivityRecord.swift` |

**Saved scans.** JSON files at `filesDir/scans/<tool>.json` (`core/data/scan/SavedScanStore.kt`). Each file holds `version` (1), `savedAt`, `stamp` and `payload`. Results and resume checkpoints use this format. A version or stamp mismatch, or an unreadable file, loads as no result. Under partial access, nothing is restored (`Shared/Utilities/SavedScanStore.swift`).

**Preferences.** DataStore uses the iOS key names from `Shared/Utilities/AppPreferences.swift:35-65`, with the defaults from :26-31.

| Key | Default or range |
|---|---|
| `defaultSwipeFilter` | `notSwipedYet` (`allMedia`, `notSwipedYet`, `notInAnyAlbum`) |
| `similarPhotoTimeWindow` | 5 s, range 1-60 |
| `blurSensitivity` | `Medium` (`Low`, `Medium`, `High`: the iOS raw values) |
| `smartCategorySensitivity` | `Balanced` (`Strict`, `Balanced`, `Broad`: the iOS raw values) |
| `largeFileThresholdMB` | 10, range 5-500, step 5 |
| `hasSeenZoomHint` | false |
| `defaultCompressionPreset` | `1080p` |
| `defaultPhotoCompressionPreset` | `high` |
| `deletePhotoOriginalsAfterCompression` | true |
| `photoCompressionSortOrder` | `recentlyAdded` |
| `cleanupRemindersEnabled` | false |
| `reminderWeekday` | ISO day 1-7, Monday = 1. Unset = the first weekday of the device locale (`WeekFields.of(Locale.getDefault())`), as iOS (`AppPreferences.swift:149-152`). iOS stores Sunday as 1. No conversion is needed, because data does not move between the platforms. |
| `recentAlbumIds` | empty. Holds up to 5 recent `RELATIVE_PATH` values, for example `Pictures/Trips/`, newest first, in one string joined with `\n` (a string set loses the order). |
| `chatAlbumIDs` | the default chat folders (§3.2). Holds `RELATIVE_PATH` values, for example `Pictures/WhatsApp/`, because the media query filters on `RELATIVE_PATH`. |
| `successfulActionCount`, `lastReviewPromptAt`, `pendingReviewMilestone` | review prompt state (§6.2). Android keeps no `hasRatedApp` (it has no Yes/No card) and no `lastStorageScanAt` (the daily scan reads `storage_snapshot`). |
| `lifetimeFreedBytes`, `lifetimeItemCount` | ledger totals cache (§5) |
| `hasCompletedOnboarding` | false |
| `hasSeenLimitedLibraryNotice` | false |
| `hapticsEnabled` | true |
| `reduceSwipeMotion` | unset. Unset follows the system animator duration scale. A set value wins. |
| `appAppearancePreference` | system (`Shared/Localization/AppAppearance.swift:70`) |
| `mediaSource` | unset = this phone; `GooglePhotos` = Google Photos (the Kotlin enum name; iOS stores `googlePhotos`, and the value never moves between the platforms). `google` flavor only (`Features/GooglePhotos/GooglePhotosViewModel.swift:5-14`). |
| `swipeUndoHintCount` | 0 (iOS `@AppStorage` in `Features/Swipe/SwipeSessionView.swift:25`) |
| `mediaStoreVersion`, `mediaGeneration.<volume>` | Android only: the last seen `MediaStore.getVersion()` and `getGeneration(volume)` (§1.6) |

The app language is not a DataStore key. AppCompat stores it (`autoStoreLocales`). iOS uses `appLanguagePreference` (`Shared/Localization/LanguagePreferenceStore.swift:16`).

### 1.6 Library change

- Register a `ContentObserver` on the image and video URIs, with descendants. Debounce 500 ms (`Services/LibraryChangeMonitor.swift`).
- Then query `GENERATION_MODIFIED` greater than the last saved generation. This finds new and changed items. Find deleted items by comparing the set of IDs (SP5).
- When the generation changes, saved scan counts expire and show "Not scanned".

---

## 2. Swipe

### 2.1 Home and deck keys

Home is `Features/Swipe/SwipeHomeView.swift:105-182`, in this order:
1. Partial-access banner. The "N moves waiting" banner (§2.6) shows here too.
2. Hero: "X of Y reviewed" and "Start with <default>".
3. Filter cards: Not Swiped Yet (default), Worst Shots ("Scans library"), Largest First ("Scans library"), All Media (with count), Photos Before a Date, Not in Any Album, Specific Album.
   - Photos Before a Date opens a date sheet with the presets 6 Months, 1 Year and 3 Years. The default is one year ago. The cutoff is 23:59:59 of the chosen day.
   - Specific Album opens a searchable list of folders, by `RELATIVE_PATH` (`Features/Swipe/SwipeAlbumPickerSheet.swift`).

Each saved deck card shows "N marked" from `markedByDeck` (`Models/SwipeDeckEntry.swift:118`).

| Entry | iOS deckKey (source) | Android deckKey | Start Over |
|---|---|---|---|
| Not Swiped Yet | `notSwipedYet` (`Features/Swipe/SwipeSessionRoute.swift:22-35`) | same | no (`Features/Swipe/SwipeSessionViewModel.swift:118-121`) |
| Worst Shots | `worstShots` | same | yes |
| Largest First | `largestFirst` | same | no |
| All Media | `allMedia` | same | yes |
| Before a date | `allMediaBefore.YYYY-MM-DD` | same | yes |
| Not in Any Album | `notInAnyAlbum` | same | yes |
| Specific Album | `album.<localId>` | `album.<RELATIVE_PATH>`, for example `album.Pictures/Trips/`. Not `BUCKET_ID`: a folder that only queued moves target has no `BUCKET_ID` yet, and queries filter on `RELATIVE_PATH`. | yes |
| Screenshots | `screenshots` | same | yes |
| Custom ID list | `nil` | `null` (not saved) | not applicable |
| Blurry tool | `blurry` (`Features/Cleanup/BlurryPhotos/BlurryPhotosView.swift:171`) | same | yes |
| Motion photo review | `livePhotos` (`Models/SwipeDeckEntry.swift:48`) | `motionPhotos` | yes |
| Text photos | `textPhotos.<age>` (`Features/Cleanup/TextPhotos/TextPhotosView.swift:150`) | same | yes |
| Smart category | `smartCategory.<cat>`; `nil` while a search is active (`Features/Cleanup/SmartCategories/SmartCategoriesView.swift:213-216`) | same | yes |
| Storage bucket | `storage.<bucketId>` (`Features/Storage/StorageDashboardView.swift:862`) | same | yes |
| Saved from apps | `storage.savedFromApp` (`Features/Storage/StorageDashboardViewModel.swift:226`) | same | yes |

When a decision other than a mark is recorded for an asset in a saved deck, its marks in all other decks are cleared (`Models/SwipeDeckEntry.swift:62-71`). An unsaved session records no deck decision, so it clears no mark (`Features/Swipe/SwipeSessionViewModel.swift:406-412`).

### 2.2 Card stack and media

Line references in this section are to `Features/Swipe/SwipeSessionViewModel.swift` unless another file is named.

- **Stack.**
  - Visible cards: 3 (`Features/Swipe/SwipeSessionViewModel.swift:204-209`).
  - Prefetch window: 10 (:921-950).
  - Detail window: 40 (:186).
- **Images.** Stack cards use `loadThumbnail`. The top card loads the full image. Release image memory when a card leaves (SWIPE-01).
- **Video.** One ExoPlayer instance. Release it when the card leaves (SWIPE-07).
- **Badges** (`Features/Swipe/CardView.swift:240-266`): Motion (tap to play), Burst, Favorite. The iCloud badge is dropped.
- **Card bottom.** Duration, date and size.
- **Top card.** Shows the review reason caption (`Features/Swipe/CardView.swift:273-281`).
- **Load failure.** "Couldn't load this photo." and "Try Loading Again". This replaces the iCloud failure text (`Features/Swipe/CardView.swift:562`).
- **Zoom** (`Features/Swipe/ZoomState.swift`):
  - Max scale 5.0 (`Features/Swipe/ZoomState.swift:15`). Double-tap scale 2.5 (:16). Latch at 1.05 (:19). Clamp the pan (:74).
  - Swipe is off while the scale is above 1.05.
- **Tip, shown once.** "Pinch or double-tap a photo to inspect it". Key `hasSeenZoomHint`.

### 2.3 Gesture and motion constants

1 iOS pt equals 1 dp. A SwiftUI spring with response r becomes a Compose spring with stiffness (2π/r)². Line references in this table are to `Features/Swipe/SwipeCardDeck.swift` unless another file is named.

| Constant | iOS value (source) | Compose value |
|---|---|---|
| Commit distance | 0.4 x card width (`Features/Swipe/SwipeCardDeck.swift:22`, resolve :58-87) | same, in dp |
| Flick | predicted 500 pt or more (`Features/Swipe/SwipeCardDeck.swift:24`) | predicted = offset + velocity x 0.5 s, 500 dp or more. Initial value; calibrate. |
| Vertical threshold | min(threshold, cardHeight x 0.4) (`Features/Swipe/SwipeCardDeck.swift:58-87`) | same |
| Album | dy < -vThreshold and abs(dy) > abs(dx), or predicted dy < -500 | same |
| Forward sign | isRightToLeft ? -1 : 1 | `LayoutDirection.Rtl` ? -1 : 1 |
| Rotation | dx / 20 degrees (`Shared/Extensions/View+Animations.swift:77-87`) | same |
| Stamp full opacity | 150 pt (`Features/Swipe/SwipeCardDeck.swift:98-108`; the album stamp uses -dy/150, `Features/Swipe/CardView.swift:817`) | 150 dp |
| Stamp style | ±15°, top padding 40, 3 pt stroke, tint 0.15 x opacity; KEEP green, DELETE red, ALBUM blue (`Features/Swipe/CardView.swift:781-787`) | same, with the fixed semantic colors |
| Fling | interpolatingSpring(duration 0.35, bounce 0) (`Features/Swipe/SwipeCardDeck.swift:506-510`) | `spring(dampingRatio = 1f, stiffness = 322f)` |
| Fling velocity | relative velocity, clamped to 0...10 (`Features/Swipe/SwipeCardDeck.swift:128-135`) | same clamp |
| Skip exit | leaves downward (`Features/Swipe/SwipeCardDeck.swift:113-123`) | same. Skip comes from the button or the key only. There is no skip gesture. |
| Snap back | spring(0.4, 0.7) (`Features/Swipe/SwipeCardDeck.swift:528`) | `spring(0.7f, 247f)` |
| Undo return | spring(0.35, 0.8) (`Features/Swipe/SwipeCardDeck.swift:285`) | `spring(0.8f, 322f)` |
| Stack reflow | scale 1 - depth x 0.05, y offset depth x 10, `.smooth(0.3)` (`Features/Swipe/SwipeCardDeck.swift:345-346`) | same values, `spring(1f, 439f)` |
| Reduce Swipe Motion | travel x 0.25, fade easeOut 0.2 s (`Shared/Extensions/View+Animations.swift:77-87`) | travel x 0.25, `tween(200, easing = EaseOut)`. No tilt, no stack scale or offset. The thresholds still use the full drag. On by default when the animator duration scale is 0. |
| Haptics | light at drag start (`Features/Swipe/SwipeCardDeck.swift:417`); at commit, light for skip and heavy otherwise (:489); warning on refusal | `GESTURE_START`, `CLOCK_TICK`, `CONFIRM`, `REJECT` (all API 30). Respect `hapticsEnabled`. |

### 2.4 Buttons, keys, accessibility

**Buttons.** The order in LTR is Delete, Skip, Undo, Album, Keep. A Compose `Row` mirrors them in RTL.
- Delete has alpha 0.4 while it is disabled (`Features/Swipe/SwipeCardDeck.swift:592`).
- `canUndo` is false while a delete batch runs or a mutation is in progress (`Features/Swipe/SwipeCardDeck.swift:213-215`).

| Action | iOS key (`Features/Swipe/SwipeCardDeck.swift` line) | Android key, LTR | Android key, RTL |
|---|---|---|---|
| Delete | ← (:590) | ← | → |
| Keep | → (:658) | → | ← |
| Skip | ↓ (:607) | ↓ | ↓ |
| Album | ↑ (:642) | ↑ | ↑ |
| Undo | ⌘Z (:624) | Ctrl+Z | Ctrl+Z |

This is a deliberate change. iOS does not mirror the arrow keys in RTL. Android mirrors them so that they match the gesture.

**TalkBack custom actions.** Keep, Delete, Skip, Add to Album, Undo, Try Loading Again, Play Video, Play Motion, Zoom In, Zoom Out.

### 2.5 Delete later, confirm once

Line references in this section are to `Features/Swipe/SwipeSessionViewModel.swift` unless another file is named.

1. **Mark** (`swipeLeft`, `Features/Swipe/SwipeSessionViewModel.swift:555-573`):
   - Add the key to the in-memory pending set and to `SavedStateHandle`.
   - Write a `marked` deck entry if the deck is saved.
   - Capture the size into `pendingDeletionSizeById`.
   - Do **not** write a `swipe_record`. Set `marksSavedForLater = false`.
   - Show no toast or snackbar: a mark is the most common action, and a top banner hid the next card's badges (Favorite among them). Undo is in the action row.
2. **Gate.** Delete is refused until the top card's image has shown (`shownAssetIds`, `Features/Swipe/SwipeCardDeck.swift:180-185`).
   - On refusal: snap back, `REJECT` haptic, toast "Delete is off until the photo loads." (`Features/Swipe/SwipeCardDeck.swift:482-488`).
3. **Exit gate (SWIPE-02).** Back, predictive back or a tab change with pending marks opens a dialog (`Features/Swipe/SessionCompletionView.swift:165-198`).
   - Options: "Delete N items", "Keep for Later" (saved deck only), "Keep All Items", Cancel.
   - The gate applies when pending is not empty and not (`marksSavedForLater` and deckKey != null).
   - A deep link that arrives while the gate applies is parked. It replays after the session ends (§7).
4. **Commit** (`commitDeletions`, `Features/Swipe/SwipeSessionViewModel.swift:714-798`):
   1. Read the still-marked keys from the store again.
   2. Snapshot which keys are present.
   3. Check each key's fingerprint (§1.1). For a key that does not match: drop its mark from the deck, do not send it, and do not credit it. Show one notice for the batch: "N items changed since you marked them and were not deleted." (draft copy).
   4. Chunk the keys into groups of 2000 or fewer.
   5. Send `createTrashRequest(true)` for each chunk. Without `MANAGE_MEDIA`, each chunk shows its own dialog.
   6. After each `RESULT_OK`, query again with `QUERY_ARG_MATCH_TRASHED = MATCH_INCLUDE`.
   7. Credit a key only if it was present before and is now trashed, or (with full access) absent.
   8. Record the ledger with kind `swipe` and the captured sizes.
   9. Call `removeEverywhere` for the credited keys.
   10. Survivors stay marked.
5. **Outcomes.**
   - Cancel on the first chunk: userDeclined. The marks stay. Show "Nothing was deleted."
   - Cancel on a later chunk: partial. Earlier chunks are credited.
   - Exception: "Failed to delete %1$d photo(s): %2$s" with Retry.
   - Coroutine cancellation: silent.
6. **Keep All Items** (`discardPendingDeletions`, `Features/Swipe/SwipeSessionViewModel.swift:812-822`): clear the marks.
7. **Keep for Later** (`keepMarksForLater`, `Features/Swipe/SwipeSessionViewModel.swift:107`): the marks persist, and the home card shows "N marked".
8. **After a credited batch.** A snackbar "Moved N items to trash" with **Restore**. Restore runs `createTrashRequest(false)` on that batch only (SAFE-20). It writes a `restored` ledger row for the items that the re-query confirms as restored (§4.2). Older batches are restored from the Recently deleted screen (§4.2).

### 2.6 Album: queued folder move

**Picker** (`Features/Swipe/AlbumPickerSheet.swift`):
- Up to 5 recent folders (`Features/Swipe/AlbumPickerSheet.swift:36`, :324-328), then the `Pictures/*` subfolders, New Album and search.
- New Album rule: not empty, no `/`, no leading `.`.
- Partial access shows its own message.
- Each row shows the path `Pictures/<name>` as a subtitle.
- "Keep Without Album" is at the end of the sheet.

**Flow.**
- The commit snaps the card back and parks it (`Features/Swipe/SwipeCardDeck.swift:491-497`).
- When the user picks a folder, write a `pending_move` row (queued), a `swipe_record(addedToAlbum, albumPath)` and an `album` deck entry. The item counts as organized.
  - iOS adds to the album at once (`Features/Swipe/SwipeSessionViewModel.swift:604-627`). Android only queues.
- If the file is already in the target folder, write no move row. The item still counts as organized.
- If the picker is dismissed, the card stays on top (`Features/Swipe/SwipeSessionViewModel.swift:635-638`). "Keep Without Album" counts as kept (:642-652).
- If the source is a chat bucket, warn: "This file belongs to <app>. After the move, the chat may show it as missing."

**Apply at session end** (the completion screen, or any exit dialog option except Cancel):
1. Trash first (§2.5).
2. Check the fingerprint of each queued key (§1.1). For a row that does not match: drop the queued move (delete the `pending_move` row), do not send it, and do not count it as moved. Show one notice for the batch: "N items changed since you filed them and were not moved." (draft copy).
3. Send one `createWriteRequest` for the queued URIs, in chunks of 2000 or fewer. With `MANAGE_MEDIA` and `ACCESS_MEDIA_LOCATION`, no dialog shows.
4. Update `RELATIVE_PATH` for each row. Set the state to applied (with `appliedAt`) or failed.

When each batch has 2000 items or fewer, at most 2 system dialogs appear: one for the trash and one for the moves. Failed rows show "Couldn't move N items." with Retry.

**Declined consent or process death.** The rows stay queued. Swipe home shows the banner "N moves waiting" with "Move now" and "Discard".

**Fallback.** If SP3 fails, a move becomes copy-then-trash: copy the file into `Pictures/<Album>/` as an owned row, then trash the original in the same batch, through the compression journal (§3.3).

### 2.7 Undo

Undo (`Features/Swipe/SwipeSessionViewModel.swift:664-712`) is blocked in three cases: while a mutation is in progress, while the picker is open (SWIPE-06), and while a delete batch runs.

| Last action | Undo effect |
|---|---|
| marked | Unmark. If the item is already trashed, drop the history entry, do not rewind, and show "That photo can't be undone anymore." |
| album, move still queued | Delete the `pending_move` row, the `swipe_record` and the deck entry. No consent is needed. |
| album, move applied (the session resumed after apply) | Reverse move to `fromRelativePath` with a new `createWriteRequest`, because the grant ended with the Activity. If the user declines: "The move back was cancelled." The entry is kept. |
| keep or skip | Delete the `swipe_record` and forget the deck entry. |

- An out-of-order undo shows "Undo your newer actions first to reach that photo."
- The card returns with `spring(0.8f, 322f)`.

### 2.8 Saved sessions

Line references in this section are to `Features/Swipe/SwipeSessionViewModel.swift`.

- A deck is saved when deckKey is not null. The deck shows its undecided cards (`undecidedDeck`, `Features/Swipe/SwipeSessionViewModel.swift:373`).
- `restoreSavedMarks` drops marks for missing IDs only with full access (`Features/Swipe/SwipeSessionViewModel.swift:380-404`).
- Not Swiped Yet is `unswipedDeck` (`Features/Swipe/SwipeSessionViewModel.swift:520-526`). It excludes a whole burst once any frame is swiped.
- Bursts are collapsed (`Features/Swipe/SwipeSessionViewModel.swift:542-553`). The keeper is the OEM cover, else the first frame. The iOS user pick is dropped.
- When a saved deck finishes, show "All Caught Up!" with Start Over and a confirm step.
  - `canStartOver` (`Features/Swipe/SwipeSessionViewModel.swift:118-121`). `startOver` removes keep, skip and album decisions and keeps the marks (:424-433).
  - Android also disables Start Over while that deck has queued moves.
- Reset Swipe Sessions (Settings) is disabled while any move is queued.
- Rotation, theme change, language change and process death keep the marks, the move queue and the deck position. Use `SavedStateHandle` and Room.

### 2.9 Completion screen (`Features/Swipe/SessionCompletionView.swift`)

- **Title** (`Features/Swipe/SessionCompletionView.swift:59-62`): "Review Changes" (marks pending), "Session Ended" (exited early) or "Session Complete".
- **Pending block** (`Features/Swipe/SessionCompletionView.swift:318-394`):
  - "%d items marked for deletion · <size>", up to 10 thumbnails.
  - "Review Marked Items" opens a grid where the user can unmark.
  - Buttons "Delete N items" and "Keep All Items".
  - Note: "Deleted items go to the trash. You can restore them for 30 days."
- **Moves block (new).** "N items to move", with the folder names.
- **Stats.** Kept, Added to albums, Skipped, Moved to trash (count and bytes).
- **Buttons.**
  - "Resume Session" (only if cards remain).
  - "Start Another Session".
  - "Go to Cleanup Tools".
  - "Share TidyByte" (only after a credited delete). It opens an `ACTION_SEND` chooser.
- **Session toolbar** (`Features/Swipe/SwipeSessionView.swift`): "N of M", an Exit button, and a trash-count button in the delete color that opens the review.
- **Error banner.** "Deletion Error" with Retry.
- **Review prompt.** `recordSessionSuccess` (`Features/Swipe/SessionCompletionView.swift:229`) drives it (§6.2).

### 2.10 Review reason (rule-based)

- **When.** After the top card shows, wait 300 ms, then analyze a 512 px image (`Features/Swipe/SwipeSessionViewModel.swift:38-53`). Never show a reason for a favorite.
- **Rule.** iOS collects facts and an on-device language model picks one (`Services/LocalPhotoIntelligence.swift:114-131`). Its fallback is `reasons.first` (:144). Android always uses the first match:
  1. Dark: luma below 0.12.
  2. Bright: luma above 0.88.
  3. Blurry: Laplacian variance below the blur sensitivity threshold. Exposure comes first because a dark or bright photo also has a low Laplacian variance (QA Wave 2 item 7).
  4. Low quality: Q below 0.35 (§2.11).
  5. Screenshot.
  6. Screen recording.
  7. Large: size at or above the large threshold.
- Checks 1 to 4 run only on photos that are not screenshots.
- **Copy.** Reuse `Services/LocalPhotoIntelligence.swift:59-70`. Drop smudge. The aesthetics reason becomes "This photo received a low quality score."

### 2.11 Worst Shots (heuristic)

- **Candidates.** Photos that are not favorites and not screenshots, with bursts collapsed (`Features/Swipe/SwipeSessionViewModel.swift:435-437`).
- **Score** (initial values; calibrate): Q = 0.5·S + 0.3·E + 0.2·F
  - S = min(1, lapVar / 300). The 300 comes from `Services/VisionAnalysisService.swift:182`.
  - E = max(0, 1 - 2·abs(luma - 0.5)), multiplied by 0.4 if the photo is dark or overexposed. This is the Similar exposure term (`Features/Cleanup/Similar/SimilarPhotosViewModel.swift:846-923`).
  - F = the lowest ML Kit eye-open probability over all faces. If there is no face or no value, F = 1.
- **Worst.** Q below 0.35, and the photo is not a utility photo. A utility photo has the documents label or is text-heavy.
- **Sort.** Q ascending, then date, then key (`Features/Swipe/SwipeSessionViewModel.swift:439-448`).
- **Error.** "Your library changed during analysis. Try Worst Shots again."

### 2.12 Swipe states

| State | UI |
|---|---|
| loading or scanning | Spinner. Worst Shots and Largest First show progress. |
| results | Card stack. |
| all reviewed | "All Photos Reviewed!" |
| filter empty | "No more photos to review with this filter." |
| saved deck finished | "All Caught Up!" with Start Over. |
| no permission | Allow Access or Open Settings. |
| partial access, nothing selected | "Select Photos" (limitedNoSelection, SWIPE-09). |
| access returned nothing | The accessReturnedNothing copy. |
| error | Card load failure; deletion error banner. |

---

## 3. Cleanup tools

### 3.0 Shared behaviour

- **Home** (`Features/Cleanup/CleanupTool.swift`, `Features/Cleanup/CleanupHomeView.swift`): 13 tools in 3 groups:
  - "Free Up Space" / "Delete what you don't need".
  - "Review & Organize" / "Decide what's worth keeping".
  - "Reclaim Without Deleting" / "Keep everything, use less room".
- **Start here.** The top tool with something to clean gets a "Start here" label, above the reclaimable hero card "You Could Free" (`Features/Cleanup/CleanupHomeView.swift:26`, `Shared/Components/ReclaimableHeroCard.swift`).
- **Badges.** Each card shows a count, "None" or "Not scanned". Counts come from derived queries or saved scans. A generation change expires them, and the badge shows "Not scanned".
- **Scan-only tools.** Duplicates, similar, blurry, smart categories and text photos (`Features/Cleanup/CleanupHomeViewModel.swift:199-200`).
- **Scan state.** idle, scanning(progress), completed. A scan keeps running after the user leaves its screen (`Features/Cleanup/ScanSupport.swift`, `ScanRunner`). Scans can be cancelled, and resume from saved checkpoints.
- **Suggested selection** (`Features/Cleanup/SharedSelection.swift:48-55`): every item that is not the keeper, **except favorites**.
  - `toggleGroup` (`Features/Cleanup/SharedSelection.swift:38-46`) can select favorites, but only on an explicit tap.
  - The keeper is never left marked.
- **Keeper ladder** (`Shared/Utilities/BestAssetSelector.swift:18-28`): burst OEM pick, then favorite, then more pixels, then newer date, then smaller key.
- **Group comparison pager** (`Shared/Components/GroupComparisonView.swift`). For duplicate, similar and burst groups: page through the group side by side, mark or keep each item, set the keeper, and see sharpness and exposure bars.
- **Delete** (`Features/Cleanup/CleanupDeletion.swift:53-98`):
  1. In-app confirm "Delete N Items", with the rewritten note from `Features/Cleanup/CleanupDeletion.swift:14`.
  2. The trash engine from §2.5, with the fingerprint check.
  3. The ledger records only credited keys, under the tool's kind.
  - Cancel is silent. A partial failure shows an error but credits what was trashed. A decline shows "Nothing was deleted."
- **Filters and sorts** (`Features/Cleanup/MediaAssetFilter.swift`, `Shared/Components/SortMenu.swift`):
  - Media: All, Photos, Videos.
  - Items: Largest, Newest, Oldest, Filename, Longest (videos only).
  - Groups: Most Items, Largest, Newest, Oldest.
- **Review in Swipe.** Each tool offers it, with the deck key from §2.1.
- **States, all tools** (`Shared/Components/CleanupToolScaffold.swift`):
  - idle: explainer and Scan button.
  - scanning: percentage and Cancel.
  - results.
  - empty: "Nothing found".
  - error: message and Retry.
  - partial access: banner; results cover the selection only; "N skipped" shows.

### 3.1 Free Up Space

**Duplicates** (`Services/DuplicateDetectionService.swift`, `Features/Cleanup/Duplicates/DuplicateFinderViewModel.swift`):
- Scan types: Exact, Visual, All. "All" removes visual groups that repeat an exact group (DUP-07).
- **Exact:**
  - Bucket by width, height, MIME type and `SIZE` (`Services/DuplicateDetectionService.swift:303-314`).
  - Hash each candidate with streamed SHA-256 (`MessageDigest`, 64 KB buffer). Photos and videos.
  - Checkpoint every 10 items.
  - iOS skips items that are not local (DUP-03). Android skips `IS_PENDING` rows only.
- **Visual:**
  - Prefilter with an 8x8 aHash, Hamming distance 12 or less (`Services/DuplicateDetectionService.swift:83`).
  - Confirm with the embedder (D1). iOS uses feature-print distance 0.5 (`Services/DuplicateDetectionService.swift:434`, :445). The Android cosine threshold for duplicates comes from SP8 (AND-49).
  - Photos only. Hashing has 0.9 of the progress weight.
- Groups are built greedily around an anchor photo.
- Exact groups start pre-selected. Visual groups start unselected.
- Actions: delete the selected items, or delete all but the keeper in one group.

**Similar Photos** (`Features/Cleanup/Similar/SimilarPhotosViewModel.swift`):
- **Clusters.** Consecutive photos at most the time window apart (`Features/Cleanup/Similar/SimilarPhotosViewModel.swift:187-207`). The window is the `similarPhotoTimeWindow` setting: default 5 s, range 1-60.
- Max cluster size 60 (`Features/Cleanup/Similar/SimilarPhotosViewModel.swift:106`).
- **Visual subgroups.** iOS uses feature-print distance 0.7 (`Features/Cleanup/Similar/SimilarPhotosViewModel.swift:100`). Android uses the embedder cosine threshold for similar photos from SP8 (AND-49).
- Analysis runs up to 6 photos at a time.
- **Best photo** (`Features/Cleanup/Similar/SimilarPhotosViewModel.swift:846-923`): 0.35 sharpness + 0.25 exposure + 0.20 resolution + 0.10 favorite + 0.10 recency.
  - A tie within 0.02 falls back to the keeper ladder.
  - Reason labels: Sharpest, Best Exposed, Highest Resolution, Most Recent, Favorite, Best Overall, Your Choice.
- A fresh scan starts with no marks. "Select Suggested" applies the suggested selection.

**Blurry** (`Features/Cleanup/BlurryPhotos/BlurryPhotosViewModel.swift`, `Services/VisionAnalysisService.swift`):
- Tabs: Blurry, Too Dark, Overexposed. Lens Smudge is dropped.
- Skip screenshots and portrait photos (`Features/Cleanup/BlurryPhotos/BlurryPhotosViewModel.swift:94-96`).
- Analyze a 512 px image (`Services/VisionAnalysisService.swift:177`). Compute the 4-neighbour Laplacian variance on 8-bit luma (:206-241).
- Blurry when the variance is below 40 (Low), 70 (Medium) or 120 (High) (`Services/VisionAnalysisService.swift:50-56`). A decode failure counts as sharp.
- Luma = 0.299R + 0.587G + 0.114B. Dark below 0.12. Overexposed above 0.88 (`Services/VisionAnalysisService.swift:283-292`).
- The score bar shows 1 - variance/300, for display only. Results remember the sensitivity of their scan.
- Checkpoint every 100 items. Report progress every 10. Show the skipped count.

**Large Files** (`Features/Cleanup/LargeFiles/LargeFilesViewModel.swift`, LF-01..13):
- Size at or above the threshold. Default 10 MB. The setting slider runs 5-500 MB in steps of 5.
- Items with unknown size are excluded.
- Filter: All, Photos, Videos. Sort: Largest, Newest, Oldest, Filename, Longest (videos only).
- Row swipe actions and multi-select.
- **Share** (`Shared/Components/ShareSheet.swift`): `ACTION_SEND_MULTIPLE` with the selected `content://` URIs and `FLAG_GRANT_READ_URI_PERMISSION`. There is no export step.

**Bursts** (`Features/Cleanup/Bursts/BurstCleanerViewModel.swift`, `Features/Cleanup/Bursts/BurstSelectionPolicy.swift`):
- Groups come from §1.3, sorted by frame count.
- Suggested selection: every frame except the keeper. Never favorites.
- Keeper copy: "Kept: camera's pick".
- **Auto-Clean.** Groups the user has not touched get the suggestion. Touched groups keep the user's choices. Shows "N bursts cleaned down to single photos".

**Screen Recordings** (`Features/Cleanup/MediaCleanerViewModel.swift`):
- Detection from §1.3. Default sort: Largest. Media filter, sort and multi-select delete.

### 3.2 Review & Organize

**Screenshots** (`Features/Cleanup/Screenshots/ScreenshotCleanerViewModel.swift:3-6`):
- Sort: Newest, Oldest, Largest. A header with count and total size.
- Select, Select All, and delete on a single item.
- Swipe deck `screenshots`.

**Text Photos** (`Features/Cleanup/TextPhotos/TextPhotosViewModel.swift:5-47`):
- Ages: 2 weeks, 1 month, 3 months, 1 year. The scan covers photos older than 2 weeks.
- Candidates: not a screenshot, not a favorite, has a date.
- Analyze a 1024 px image (`Features/Cleanup/TextPhotos/TextPhotosViewModel.swift:311`) with ML Kit text recognition v2.
- Text-heavy: 80 or more alphanumeric characters, or 4 or more lines with 40 or more characters.
  - Count only elements with confidence 0.5 or more when ML Kit returns a confidence (`Services/VisionAnalysisService.swift:350-372`).
- Sort: Oldest, Newest, Largest.

**Smart Categories** (`Services/PhotoCategorizationService.swift`, `Features/Cleanup/SmartCategories/SmartCategoriesViewModel.swift`):
- **Categories.** memes, documents, food, pets, nature, selfies, savedFromApps, other. A photo can be in several. Photos only.
- savedFromApps comes from the origin and needs no image (`Services/PhotoCategorizationService.swift:80-82`).
- **Image.** 512 px (`Services/PhotoCategorizationService.swift:85`), ML Kit base labeler.
- **Label floor.** 0.30 Strict, 0.20 Balanced, 0.10 Broad (`Services/VisionAnalysisService.swift:77-91`).
- **Label mapping.**
  - Normalize labels (`Services/PhotoCategorizationService.swift:190-195`), then map them with the taxonomy (:162-181).
  - Rebuild the taxonomy against the ML Kit label list. `LabelMapTest` checks that every key resolves.
- **Text coverage.** The sum of text-box areas divided by the image area, compared with 0.18, 0.12 or 0.08. Above the threshold, a screenshot becomes memes and any other photo becomes documents (`Services/PhotoCategorizationService.swift:147-149`).
- **Selfies.** The largest face area is 0.10 of the image or more (`Services/PhotoCategorizationService.swift:152`).
- **Other.** Analyzed, but no category matched (`Services/PhotoCategorizationService.swift:97`).
- **Checkpoint.** Every 10 items.
- **Search.** Keyword search over the stored labels. Port `Services/LocalPhotoIntelligence.swift:31-41`:
  - Unsupported words show a message: not, no, without, excluding, except, or, and a `-` prefix.
  - Connector words are removed.
  - Limits: 8 groups, 16 exclusions, 300 characters.
  - While a search is active, the deck key is `null`.

**Chat Media** (`Features/Cleanup/MediaCleanerView.swift`, `Features/Cleanup/ChatAlbumSelection.swift:6`):
- **Buckets.** Match `BUCKET_DISPLAY_NAME` or `RELATIVE_PATH`, case-insensitive:
  - WhatsApp Images, Video, Animated Gifs.
  - WhatsApp Business Images, Video.
  - Telegram Images, Video.
  - Signal, Messenger, LINE, WeiXin or WeChat.
  - Viber Images, Videos.
- The user can change the list. It is stored in `chatAlbumIDs`.
- Group by bucket.
- **Notice** (replaces `Features/Cleanup/MediaCleanerView.swift:22`): "These files belong to the chat app. Deleting moves them to the trash, and the chat shows them as missing. Your messages are not deleted."

### 3.3 Reclaim Without Deleting

**Shared engine** (`Shared/Utilities/CompressionBatchRunner.swift`, `Shared/Utilities/CompressionJournal.swift`):
- **Order.** Sequential, largest size first, key as tiebreak (COMP-12).
- **Per item.**
  1. `beginPending`. If it throws, abort this item.
  2. Set `saveAttempted` just before the MediaStore insert (`IS_PENDING=1` until the bytes are written).
  3. `recordReplacement(key, size)`.
  4. `finalize`.
- **Not smaller.** If the output is not smaller than the original (`Services/PhotoCompressionService.swift:122`, `Services/VideoCompressionService.swift:228`), delete the app's own output and set the outcome to skipped.
- **Order of writes.** All copies first. Then trash all originals in one confirm at the end, in the foreground, in chunks of 2000, with the fingerprint check.
  - Copy note: "Step 2 of 2 · Confirm to move the originals to trash".
- **Copy only.** `deletePhotoOriginalsAfterCompression = false` sets the outcome to kept. The screen has its own "Delete Originals" toggle. Its default comes from Settings.
- **Metadata carried to the copy.** `DATE_TAKEN`, the same `RELATIVE_PATH`, `IS_FAVORITE`, EXIF and XMP dates, GPS and orientation. The iOS hidden flag is dropped.
- **Background.** A WorkManager foreground worker encodes and saves. Service type `mediaProcessing` on all API levels. The type is new in API 35, but the docs allow it on earlier levels. SP10 checks it on API 34. If it fails there, use `dataSync` on API 34 and below. Start the worker only while the app is visible. The originals commit waits for the app to be in the foreground.
- **Reconcile.** On app launch and when a tool opens, with full access only (`Shared/Utilities/CompressionJournal.swift:354-356`). Not while a compression batch is active (AND-33).
  - Each pending row resolves by what is in the library. The journal never trashes or deletes.
    - Original and copy both present: kept. The original stays until the user confirms.
    - Only the copy present: completed.
    - Copy absent: failed.
  - "Original exists" means the row is present and `IS_TRASHED=0`.
  - The compression tools list kept originals whose record has `deletesOriginal = true` and offer to move them to the trash through the normal consent flow (AND-33, AND-35, AND-36).
- **Free-space guard.** If free space is less than 2 x the selected size, refuse to start (`Features/Cleanup/PhotoCompression/PhotoCompressionViewModel.swift:480-483`, `Features/Cleanup/VideoCompression/VideoCompressionViewModel.swift:315-320`).
- Exclude the app's own copies (`savedCopyIds`) from candidates.

**Motion Photos** (`Features/Cleanup/LivePhotos/LivePhotosConverterViewModel.swift`, `Features/Cleanup/LivePhotos/LivePhotoSwipeReview.swift`):
- **Estimate.** The exact video size from the metadata. iOS estimates about half the file size.
- **Conversion.**
  1. Copy the bytes `[photoStart, photoStart + photoSize)`.
  2. Set the XMP MotionPhoto and MicroVideo flags to 0 and remove the offsets (SP13).
  3. Run the shared engine to save the copy and trash the originals.
- **Ways in.** Convert one photo, Convert All, or the swipe review.
- **Swipe review.** Forward is Convert. Backward is Keep (`keepMotion`). Both are mirrored in RTL. Deck `motionPhotos`. The end grid has toggles and Convert Now, Keep for Later, Discard and Start Over.
- **Row states.** Copy saved, completed, failed. Retry shows when the originals were kept.
- **Playback.** Media3 plays the embedded video (SP11).

**Video Compression** (`Services/VideoCompressionService.swift`, `Features/Cleanup/VideoCompression/VideoCompressionViewModel.swift`):
- **Presets.** 1080p (long edge 1920, 8 Mbps), 720p (1280, 4 Mbps), 480p (640, 2 Mbps). Default 1080p.
- `effectivePreset` never makes a video larger or raises its bitrate (COMP-10).
- **Encoder.** Media3 Transformer with the D5 codec. Audio is passed through. Output is MP4.
- **Estimate.** bitrate / 8 x duration (`Features/Cleanup/VideoCompression/VideoCompressionViewModel.swift:168-175`).
- A preset and a size estimate for each row, and one preset for all selected rows. Sort: Largest, Newest, Oldest, Longest.
- **States.** waiting, exporting, copySaved, completed, keptOriginal, failed.
- The screen stays on while a batch runs in the foreground.
- **Compression history** (`Features/Cleanup/VideoCompression/CompressionHistoryView.swift`): a screen that lists `compression_record` rows with the original size, the new size, the outcome and the date. Bytes saved count completed rows only (COMP-01).

**Photo Compression** (`Services/PhotoCompressionService.swift`, `Features/Cleanup/PhotoCompression/PhotoCompressionViewModel.swift`):
- **Candidates.** Not a motion photo, not one of the app's copies, 2 MB or more (`Features/Cleanup/PhotoCompression/PhotoCompressionPolicy.swift:2`), and not HEIF, AVIF or WebP unless "Show All" is on.
- **Presets.** High (full size up to 6144 px, quality 0.8), Balanced (3024 px, 0.6), Space Saver (2048 px, 0.5).
- **Max-size mode.** Targets 1, 2, 3, 4.5, 5 or 10 MB, starting at quality 0.9.
  - Search sizes: full, 4032, 3024, 2048, 1536, 1024.
  - For each size, binary-search the quality between 0.3 and 0.9.
- **Encoder.** D6. The file extension follows the output format.
- **Size preview.** "Check Result Sizes" measures the output without saving it. Rows show the real size, "Can't fit", "Already under limit", or an estimate.
- **Sort.** Recently Added, Date Taken, Largest First (`Features/Cleanup/PhotoCompression/PhotoCompressionViewModel.swift:4-5`).
- Unknown size: skip with "Size unknown, skipped" (COMP-07).
- Check for cancel before the swap (COMP-08).
- A "saving copies" progress state shows when the originals are kept.

---

## 4. Storage

### 4.1 Storage dashboard

Sources: `Features/Storage/StorageDashboardView.swift`, `Features/Storage/StorageDashboardViewModel.swift`, `Models/MediaLibraryStats.swift`.

- **Device storage.** `StorageStatsManager` total and free bytes for `UUID_DEFAULT`.
  - Show "Almost full" when used is more than 0.9 of total (`Features/Storage/StorageDashboardView.swift:694`). Use text, not color alone.
  - "Apps and other" = used - media. "What Else Uses Storage" has an Open Settings button (`Settings.ACTION_INTERNAL_STORAGE_SETTINGS`).
- **Library breakdown.** A donut chart of photos, videos, screenshots, motion photos and other. Legend rows open the matching tools.
- **"You Could Free" wins** (`ReclaimBucketer`, `Models/MediaLibraryStats.swift:89-151`). The buckets do not overlap. Take them in this order:
  1. Screenshots, full size.
  2. Motion photos, size / 2.
  3. Videos over 100 MB, size / 2.
  4. Saved from apps, full size.
  5. Large files at or above the threshold, full size.

  Titles come from `Features/Storage/StorageDashboardViewModel.swift:202-246`. Each win opens its tool or a `storage.*` deck ("Review now").
- **Your Savings card.** Opens Activity (§5).
- **Recently deleted row.** Shows the trashed item count and size. Opens §4.2.
- **Where Your Storage Goes.** By Year (Unknown last) or By Source (Camera, Saved from Apps, Screenshots, Unknown). Rows open `storage.<id>` decks.
- **Trend.** A 30-day library size chart. One snapshot per day. Snapshots are pruned after 60 days.
- **Pull to refresh.**
- **Unknown size.** If any size in a total is unknown, the total shows the text "Size unknown", not a number (SAFE-19).

### 4.2 Recently deleted

There is no system trash screen and no public intent that opens one. The app has its own screen (AND-50). It replaces the iOS Recently Deleted shortcut (`photos-redirect://`) and `Shared/Components/RecentlyDeletedNotice.swift`.

- **Entry points.** The Storage dashboard (§4.1) and Settings > Data (§6.1).
- **Query.** `MediaStore.Files`, images and videos, with `QUERY_ARG_MATCH_TRASHED = MATCH_ONLY`. Sort by `DATE_EXPIRES`, soonest first.
- **List.** A grid of thumbnails. Each item shows its size and the days left until `DATE_EXPIRES`. A header shows the count and total size.
- **Restore.** The user selects items, or selects all, then taps Restore. Send `createTrashRequest(uris, false)` in chunks of 2000. After each `RESULT_OK`, query again. Restored items leave the list. Cancel keeps the list as it was.
- **Note.** "Items stay in the trash for up to 30 days. Then Android deletes them for good." SP1 confirms the period.
- **No permanent delete.** The screen has no "Delete now" and no "Empty trash" action. SAFE-04 bans permanent delete. Items leave the trash only when Android deletes them at expiry, or when the user restores them.
- **Ledger.** Every in-app restore (this screen and the snackbar Restore in §2.5) writes one `cleanup_activity` row with kind `restored`. Its itemCount and freedBytes are negative, and cover only the items that the re-query confirms as restored. The ledger stays append-only. The lifetime totals and the widget figure therefore go down by the restored amount.
- **Partial access.** The list shows only the items the app can see.
- **Fallback.** If SP1 shows that the app cannot see trashed rows it does not own, keep the `trashed_item` table (§1.5). Write a row for each credited key. List only those rows. Prune rows that are past `expiresAt` or are no longer trashed.

---

## 5. Activity

Sources: `Features/Activity/ActivityView.swift`, `Features/Activity/ActivityViewModel.swift`, `Shared/Utilities/CleanupActivitySummary.swift`.

- **Ledger.** Append-only (`Shared/Utilities/CleanupLedger.swift:48`, :79). Kinds: the 13 tools, swipe, and `restored`. A `restored` row has a negative itemCount and negative freedBytes (§4.2). Lifetime totals are cached in DataStore (`lifetimeFreedBytes`, `lifetimeItemCount`) for the widget.
- A compression row counts only when it is completed (COMP-01). If a read fails, keep the cached totals.
- **Screen.**
  - Hero: freed bytes.
  - "items, all time".
  - Active days and "this month".
  - 30-day chart.
  - "Where It Came From", by tool. Restores show as one "Restored" row with a negative value.
  - "Recent Cleanups": the latest 25. A restore shows as "Restored".
- **Note.** "Space comes back when items leave the trash, after up to 30 days."

---

## 6. Settings, review prompt, reminders, onboarding

### 6.1 Settings

Source: `Features/Settings/SettingsView.swift`.

- **Permissions.** Status, with Allow Access, Open Settings and Select More Photos. On API 31+, the `MANAGE_MEDIA` status with a link to grant it (§1.4).
- **Privacy note.** The standard text, or the Google variant (`Features/Settings/SettingsView.swift:198-199`) in the `google` flavor.
- **Language.** Automatic plus 20 languages, through `AppCompatDelegate.setApplicationLocales`. Changes apply at once. On API 33+, a link opens the system app language setting (`Settings.ACTION_APP_LOCALE_SETTINGS`). Show the English fallback note.
- **Appearance.** System, Light, Dark. Key `appAppearancePreference`.
- **Haptics.** On or off. Key `hapticsEnabled`. Every haptic call checks it.
- **Swipe.** Default Filter. Reduce Swipe Motion.
- **Cleanup.** Similar time window 1-60 s (step 1). Blur Low, Medium, High. Category Strict, Balanced, Broad. Large threshold 5-500 MB (step 5).
- **Compression.** Video preset. Photo preset. Delete Originals After Compressing.
- **Reminders.** On or off, and the weekday (§6.3).
- **Data.**
  - Reset Swipe Sessions, with the confirm text from `Features/Settings/SettingsView.swift:585`. Disabled while any move is queued.
  - Clear Saved Scans, with the confirm text from `Features/Settings/SettingsView.swift:594`.
  - Recently deleted (§4.2).
  - Swipe Guide. It opens the onboarding pages again (§6.4).
- **Feedback.**
  - Report a Bug and Request a Feature: email through `ACTION_SENDTO` with a `mailto:` URI.
  - Rate on Google Play: the D3 `market://` link, with the https fallback.
  - Share TidyByte: an `ACTION_SEND` chooser.
  - Support link: none. The owner decided the app stays free with no support link, on iOS and Android.
- **About.** Version, build, and licenses from a static asset.

### 6.2 Review prompt

Sources: `Shared/Components/HappyPathPromptCard.swift`, `Shared/Components/HappyPathCelebrationModifier.swift`, `Shared/Utilities/AppPreferences.swift:270-275`.

- **Trigger.** Cleanup milestones 1, 3, 10 and 25, then every 50th (`Shared/Utilities/AppPreferences.swift:270`). At most once in 60 days (:275). Never again after the user rates. A milestone that an early exit misses waits for the next success (`pendingReviewMilestone`).
- **Step 1.** "Enjoying TidyByte?" with Yes and No.
- **Yes.** Request the Play In-App Review flow (D3). Also show "Rate on Google Play" (the `market://` fallback) and "Share TidyByte". Play does not tell the app whether the user rated. The Android build has no Yes/No card (it never draws its own rating dialog), so it keeps no `hasRatedApp` flag.
- **No.** Offer to send feedback by email.
- Never attach the In-App Review flow directly to a button. Catch its failures.

### 6.3 Reminders

Source: `Services/NotificationService.swift`.

- A weekly WorkManager job on the chosen day at 10:00 (`Services/NotificationService.swift:7`). WorkManager timing can drift. This is accepted.
- Work name `weekly-cleanup-reminder`.
- Title: "Time for a Photo Cleanup".
- Bodies: "Last scan, %1$s: %2$s to review.", a variant for selected photos, or the generic fallback.
- Notification channel: "Reminders". Tapping the notification opens Cleanup.

### 6.4 Onboarding

Source: `Features/Onboarding/OnboardingView.swift`.

- Pages: "Swipe Through Your Library" (with a gesture preview: left deletes, up files to an album, right keeps; mirrored in RTL), "Nothing Leaves Your Device", "Access to Your Photos". Skip is available.
- Page 3 requests the permissions from §1.4.
- Partial access continues with the banner. Denied continues to the Swipe empty state.
- Onboarding shows until `hasCompletedOnboarding` is true. "Swipe Guide" in Settings opens it again.

---

## 7. Widget, shortcuts, deep links

**Glance widget** (`ios/TidybyteWidget/`, `Shared/Utilities/WidgetSnapshotCoordinator.swift`): small and medium sizes.
- It reads only the snapshot:
  - capturedAt.
  - used and total bytes.
  - screenshot count and bytes.
  - large-file count and bytes.
  - reclaimable bytes.
  - lifetime freed.
- Links open Storage, Screenshots and Large Files. A button opens Activity.
- It uses the app's chosen language and layout direction.
- `updateAll` runs after each snapshot write.
- Snapshot timing: debounce 1500 ms after a library change, plus a daily worker. The app also runs the daily scan when it comes to the foreground (`ProcessLifecycleOwner` ON_START), if it did not run that day.

**Deep links** (`App/DeepLink.swift`, `App/AppNavigation.swift`):
- `tidybyte://storage`
- `tidybyte://cleanup/<tool>`, using the iOS tool IDs, with `livePhotos` replaced by `motionPhotos`.
- `tidybyte://activity`
- `tidybyte://swipe`
- While a swipe session has unconfirmed marks, a link is parked. The exit gate (§2.5) shows first, and the link replays after it.

**Static launcher shortcuts (4)** (`AppIntents/TidybyteShortcuts.swift`, `AppIntents/CleanupIntents.swift`): Start session, Clean screenshots, Show storage, Show savings.
- Find Duplicates and Compress Videos are reachable by deep link only.
- The Free Space answer-in-place intent is dropped. The widget shows the figure.

---

## 8. Google Photos (`google` flavor only)

Sources: `Features/GooglePhotos/GooglePhotosHomeView.swift`, `Features/GooglePhotos/GooglePhotosViewModel.swift`, `Features/GooglePhotos/GooglePhotosScanner.swift`, `Services/Google/GoogleAuthService.swift`, `Services/Google/GooglePhotosAPI.swift`.

**Gate.** The source is hidden unless the client ID is set and Play services is present (`GooglePhotosGateTest`). This is the same rule as iOS, which ships with an empty client ID. It ships last and is labelled "unverified end to end": it needs an Android OAuth client with the Play signing SHA-1, which the owner must create.

**Media source switch.** A `SegmentedButton` "This phone" / "Google Photos" on the Cleanup and Storage tabs. Key `mediaSource`.

**Flow.**
1. Sign in with D2. Scopes: `photospicker.mediaitems.readonly` and `drive.file`. Call `authorize()` again each session. The app stores no refresh token.
2. Create a picker session at `photospicker.googleapis.com`.
3. Open `pickerUri` in a Custom Tab.
4. Poll until `mediaItemsSet`. Default interval 3 s, timeout 1800 s.
5. List the media items.
6. Fetch 512 px previews. At most 6 size requests at a time.
7. Scan:
   - aHash prefilter, then the embedder (D1). Similar and duplicate groups use the SP8 thresholds. A duplicate also needs identical dimensions.
   - blurry: the user's blur sensitivity.
   - screenshots and recordings: by filename, or a PNG with aspect ratio 1.7-2.4.
   - large videos: at or above the large-file threshold.
8. Review sheet. Google has no delete API. The sheet lists the selected items by size, with a copy-filename button. "Open in Google Photos" opens the app, else https://photos.google.com/. "Mark as Deleted" hides the items in TidyByte only.

**Other.**
- Storage quota comes from Drive `about`: total usage and limit, "Photos & Gmail", and Drive.
- Source labels: "This phone" and "Google Photos".
- A counter guards against a sign-out during a scan.

---

## 9. Cross-cutting

- **RTL.** Mirrored layouts, mirrored swipe forward sign and mirrored keys (§2.3, §2.4).
- **Accessibility.** Custom actions, content descriptions, 48 dp touch targets, Reduce Swipe Motion.
- **Edge-to-edge.** Enforced at target 35+.
- **Navigation.** `NavigationSuiteScaffold` with 4 tabs: Swipe, Cleanup, Storage, Settings. A bottom bar on phones, a navigation rail on tablets and foldables. Each tab has its own back stack.
- **Back.** The exit gate intercepts predictive back.
- **Network.** None unless Google Photos is signing in or signed in.
- **App start.** Open the Room database. If it cannot open, fall back to an in-memory database. If that also fails, show the database error state (`App/TidybyteApp.swift`).
- **Lifecycle.**
  - Activity recreation and process death keep marks and queued moves.
  - When the app goes to the background (`ProcessLifecycleOwner` ON_STOP), flush the saved scans on an app-scoped coroutine (`App/RootView.swift:132-134`).
  - `onTrimMemory` clears the thumbnail cache (`Shared/Utilities/ImageCache.swift`).
- **Charts.** Drawn on a Compose `Canvas`. No chart library.
- **Performance** (SP6). With 25,000 items: first swipe card in under 2 s, full query in under 1.5 s, warm thumbnail p95 under 30 ms. Thumbnails use `ContentResolver.loadThumbnail` with an `LruCache`.

---

## 10. Dropped or replaced

| iOS | Android | Reason |
|---|---|---|
| iCloud badge, download, iCloud-only skip | Dropped. `IS_PENDING` rows are excluded. | MediaStore rows are local. |
| iCloud Status card (Storage) | Dropped. | MediaStore rows are local. |
| Recently Deleted shortcut (`photos-redirect://`) and notice | Restore on the trash snackbar, and the Recently deleted screen (§4.2). | There is no public intent for the system trash. |
| Lens Smudge tab and review reason | Dropped. | No model in the allowed libraries. |
| Camera Formats card (Cinematic and Spatial) | Dropped. | No such formats. |
| Hidden flag | Dropped. | No MediaStore column. |
| Siri phrases (`Resources/AppShortcuts.xcstrings`), App Intents, answer-in-place | 4 launcher shortcuts and the widget. | No equivalent. |
| Live Photos | Motion photo converter. | Platform format. |
| Foundation Models reason and natural-language search | Rule-based reason. Keyword search. | On-device only. |
| Vision aesthetics score | Heuristic Q (§2.11). | No equivalent. |
| Burst user pick | OEM cover. | No user pick on Android. |
| "Restricted" permission state | Dropped. | No equivalent. |
| BGContinuedProcessingTask | WorkManager foreground worker. | Platform. |
| ResourceCache (`Services/PhotoLibraryService.swift:1695`) | Dropped. | `SIZE` is a MediaStore column. |
| App Group store (`Shared/Widget/AppGroupStore.swift`) | Dropped. | The Glance widget runs in the app process. |
| Keychain token storage | Dropped. | `AuthorizationClient` keeps no refresh token. |

---

## 11. Out of scope

- Accounts, ads, in-app purchases, analytics and crash SDKs. iOS has no purchases either.
- Wear OS, TV and Auto.
- Cloud backup.
- Moves across storage volumes. A move goes to `Pictures/` on the same volume.
- Permanent delete of any kind, including "Empty trash".
- Website changes, until the Play listing is live.
- Play Console submission and the Play "Photo and Video Permissions" declaration. AND-48 drafts that text. The owner submits.

---

## 12. Safety contract (acceptance tests)

Each test must pass before release. Layer key: U = JVM unit, R = Robolectric, I = instrumented (QA lane, emulator).

1. **SAFE-01 RTL swaps keep and delete.** U, R.
   - Given `LayoutDirection.Rtl`: dx = -0.41 x width gives keep; dx = +0.41 x width gives delete; predicted -501 dp gives keep.
   - Given LTR: the reverse.
   - In RTL, ← gives keep and → gives delete.
   - The KEEP stamp shows on the forward side.
   - Tests: `SwipeResolverTest.rtlMirrorsKeepAndDelete`, `SwipeKeysTest.rtlMirrorsArrowKeys`.
2. **SAFE-02 Delete is disabled until the image shows.** R.
   - While the top card's key is not in `shownAssetKeys`:
     - the gesture snaps back with `REJECT` and the toast "Delete is off until the photo loads.";
     - the button has alpha 0.4 and is disabled;
     - the ← key does nothing.
   - After a load failure, delete stays disabled until a reload succeeds.
   - Test: `SwipeDeleteGateTest.deleteRefusedBeforeImageShown`.
3. **SAFE-03 Nothing is deleted before confirm.** U, I.
   - Do 20 marks, put the app in the background, rotate, undo, and open each tool.
   - The fake TrashGateway records 0 calls until "Delete N items" (Swipe) or the "Delete N Items" confirm (tool).
   - On a device, the MediaStore count does not change.
   - Test: `NoDeleteBeforeConfirmTest`.
4. **SAFE-04 Deletes go to the trash only.** Script, I.
   - `scripts/check-no-permanent-delete.sh` fails the build if `ContentResolver.delete`, `createDeleteRequest` or `File.delete` is used on a media URI outside the allowlist.
   - The allowlist contains only the app's own pending or not-smaller compression output.
   - After confirm, `IS_TRASHED=1`, and Restore brings the item back.
   - The Recently deleted screen has no permanent delete action.
   - Tests: `TrashRoundTripTest`, `TrashRestoreTest`.
5. **SAFE-05 Favorites are never auto-selected.** U.
   - A favorite that is not the keeper is excluded from:
     - suggested selections (duplicates, similar, bursts);
     - Worst Shots and Text Photos candidates;
     - the review reason.
   - `toggleGroup` adds the favorite only on an explicit tap.
   - Tests: `SharedSelectionTest.favoritesNeverSuggested`, `WorstShotsTest.excludesFavorites`, `TextPhotoPolicyTest.excludesFavorites`.
6. **SAFE-06 The keeper is never selected.** U. Test: `SharedSelectionTest.keeperNeverMarked`.
7. **SAFE-07 The ledger credits only what was removed.** U.
   - 5 keys are requested: 1 vanished before the request, and 1 is still present and not trashed after `RESULT_OK`.
   - Then the ledger itemCount = 3, and freedBytes = the sum of the 3 sizes captured before the request.
   - Under partial access, absence alone is never credited.
   - A key whose fingerprint no longer matches (§1.1) loses its mark, is not sent and is not credited. One notice shows the count.
   - Tests: `TrashCommitTest.creditsOnlyConfirmedRemovals`, `.partialAccessAbsenceNotCredited`, `.fingerprintMismatchNotSent`.
8. **SAFE-08 User cancel.** U.
   - `RESULT_CANCELED` on the first chunk: the ledger does not change, the marks and the tool selection stay, and "Nothing was deleted." shows.
   - Test: `TrashCommitTest.userCancelKeepsMarks`.
9. **SAFE-09 Chunks and partial failure.** U.
   - 4500 keys go out as chunks of 2000, 2000 and 500. Without `MANAGE_MEDIA`, each chunk has its own consent. Cancel chunk 2.
   - Then chunk 1 is credited, 2500 keys stay marked, and the error shows the count. Retry sends only the survivors.
   - An exception in a chunk credits nothing from that chunk.
   - Tests: `TrashCommitTest.chunksAt2000`, `.cancelMidChunkCreditsEarlierChunks`, `.exceptionCreditsNothingForChunk`.
10. **SAFE-10 Compression keeps the original when the result is not smaller.** U.
    - When the output is the same size or larger (photo, video or motion photo):
      - the output is removed;
      - the original is untouched;
      - the outcome is skipped;
      - no ledger row is written.
    - Test: `CompressionRunnerTest.keepsOriginalWhenNotSmaller`.
11. **SAFE-11 Crash-safe journal recovery.** U, I.
    - Kill the process after each step: beginPending, saveAttempted, insert, recordReplacement, trash.
    - On the next launch, each pending row resolves to one outcome. The journal never trashes or deletes.
      - Original and copy both present: kept. The original stays until the user confirms.
      - Only the copy present: completed.
      - Copy absent: failed.
    - Partial access: no reconcile.
    - Tests: `CompressionJournalTest.resolutionTable`, `.crashAfterEachStepNeverLosesTheOriginal`, `.partialAccessSkipsReconcile`, `CompressionCrashRecoveryTest`.
12. **SAFE-12 No network unless Google Photos is signed in.** Build check, I.
    - The `standard` merged manifest has no `INTERNET` permission. `aapt2 dump permissions` on the `standard` APK shows no `INTERNET` line.
    - Both flavors have the ML Kit `datatransport` CCT backend removed.
    - In the `google` flavor, signed out: `TrafficStats` tx and rx for the app UID stay at 0 across onboarding, all scans, compression and the widget.
    - Tests: `ManifestNoInternetTest`, `NoTrafficWhenSignedOutTest`.
13. **SAFE-13 Recreation and process death keep state.** I.
    - Mark 5 and queue 2 moves.
    - Rotate: the same state remains.
    - `am kill` while in the background, then open the app again: the marks are restored and the "2 moves waiting" banner shows.
    - Test: `SwipeProcessDeathTest`.
14. **SAFE-14 Move queue safety.** U, I.
    - Nothing moves before session end.
    - A declined consent keeps the queue.
    - Undo before apply removes the queued move and sends no write request.
    - Undo after apply sends a reverse move to `fromRelativePath`.
    - A queued move whose fingerprint no longer matches is dropped from the queue, is not sent and is not counted as moved. One notice shows the count.
    - Tests: `MoveQueueTest.*`, `MoveApplyTest`, `MoveApplyTest.fingerprintMismatchDropped`.
15. **SAFE-15 Exit gate.** R.
    - Back, predictive back or a tab change with pending marks opens the dialog. Cancel keeps the session.
    - A deep link that arrives during a session with pending marks is parked until the gate resolves.
    - Test: `ExitGateTest`.
16. **SAFE-16 Undo safety.** U.
    - Undo of a credited delete does not rewind and shows "That photo can't be undone anymore."
    - Undo is blocked while the picker is open and during a commit.
    - Test: `SwipeUndoTest`.
17. **SAFE-17 Partial-access guards.** U.
    - `vanishedIds` is empty.
    - Marks for unseen keys are kept.
    - Reconcile is skipped.
    - Test: `PartialAccessSafetyTest`.
18. **SAFE-18 Free-space guard.** U.
    - If free space is less than 2 x the selected size, no job starts.
    - Test: `CompressionSpaceGuardTest`.
19. **SAFE-19 Unknown size.** U.
    - Photo compression skips the item.
    - Largest First sorts it last.
    - A storage total that includes it shows the text "Size unknown", not a number.
    - Test: `UnknownSizeTest`.
20. **SAFE-20 Restore matches the batch.** I.
    - The snackbar Restore un-trashes exactly the last credited batch.
    - The Recently deleted screen restores exactly the selected items.
    - Each restore writes one `restored` ledger row with a negative itemCount and negative freedBytes for the items the re-query confirms as restored. An item that the re-query does not confirm is not in the row. The lifetime totals go down by the same amount.
    - Tests: `TrashRestoreTest`, `RecentlyDeletedTest`, `CleanupLedgerTest.restoreWritesNegativeRow`.
